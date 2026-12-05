import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpExchange;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.Executors;

/** 本地 Java 编辑台；绑定一个原包版本，凭据始终留在进程内。 */
final class Studio {
    static void reply(HttpExchange exchange,int status,byte[] data,String type) throws Exception {
        exchange.getResponseHeaders().set("Content-Type",type);
        exchange.getResponseHeaders().set("Cache-Control","no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options","nosniff");
        exchange.getResponseHeaders().set("Content-Security-Policy","frame-ancestors 'none'");
        exchange.sendResponseHeaders(status,data.length);
        try(var output=exchange.getResponseBody()){output.write(data);}
    }
    static void start(Path source,String parent,int port) throws Exception {
        Path version=AiRing.verify(source,parent);
        AiRing.require(port>=1024&&port<=65535,"invalid studio port");
        Path folder=AiRing.dir(source.resolve("studio"),true);
        Path initial=folder.resolve("project-"+UUID.randomUUID()+".json");
        Project.exportProject(version,initial);
        byte[] project=AiRing.read(initial,Project.PROJECT_LIMIT);
        String token=UUID.randomUUID().toString();
        String origin="http://127.0.0.1:"+port;
        String html;
        try(var resource=Studio.class.getResourceAsStream("/studio.html")){
            AiRing.require(resource!=null,"studio resource missing");
            html=new String(resource.readAllBytes(),StandardCharsets.UTF_8).replace("__BRIDGE_TOKEN__",token);
        }
        byte[] page=html.getBytes(StandardCharsets.UTF_8);
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",port),0);
        server.setExecutor(Executors.newSingleThreadExecutor());
        server.createContext("/",exchange->{
            try{
                AiRing.require(("127.0.0.1:"+port).equals(exchange.getRequestHeaders().getFirst("Host")),"invalid host");
                String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();
                if(path.equals("/")&&method.equals("GET")){reply(exchange,200,page,"text/html; charset=utf-8");return;}
                AiRing.require(token.equals(exchange.getRequestHeaders().getFirst("X-Studio-Token")),"invalid session");
                String requestOrigin=exchange.getRequestHeaders().getFirst("Origin");
                AiRing.require(requestOrigin==null||requestOrigin.equals(origin),"invalid origin");
                if(path.equals("/api/project")&&method.equals("GET")){reply(exchange,200,project,"application/json; charset=utf-8");return;}
                if(!path.equals("/api/draft")||!method.equals("POST")){reply(exchange,404,"{}".getBytes(StandardCharsets.UTF_8),"application/json");return;}
                AiRing.require(origin.equals(requestOrigin),"origin required");
                AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                byte[] input=AiRing.read(exchange.getRequestBody(),Project.PROJECT_LIMIT);
                JsonNode parsed=Project.JSON.readTree(input);
                AiRing.require(parsed!=null&&parsed.isObject(),"invalid project");
                AiRing.require(!parsed.path("showCover").asBoolean(),"请关闭将封面作为正文首图；当前稿件协议要求四张正文图片");
                Path edited=folder.resolve("project-"+UUID.randomUUID()+".json");AiRing.put(edited,input);
                Path revision=Project.importProject(source,parent,edited);
                String hash=revision.getFileName().toString();
                Path attempt=folder.resolve("send-"+hash+".json");
                AiRing.require(!Files.exists(attempt),"该修订稿已有发送记录，请先核对草稿箱和本地回执，避免重复发送");
                Path inventory=Wechat.check(source,hash,true);
                Path duplicate=Wechat.duplicateScan(source,hash,inventory,edited);
                JsonNode scan=Project.JSON.readTree(AiRing.read(duplicate,1024*1024));
                AiRing.require(scan.path("state").asText().equals("no-exact-match"),"草稿箱存在相同标题或原文链接，已停止发送");
                ObjectNode receipt=Project.JSON.createObjectNode().put("state","sending").put("sha256",hash);
                AiRing.put(attempt,Project.JSON.writeValueAsBytes(receipt));
                try{
                    Path ledger=Wechat.create(source,hash,edited,inventory,duplicate);
                    receipt.put("state","readback-verified").put("ledger",ledger.toString());
                    Files.write(attempt,Project.JSON.writeValueAsBytes(receipt));
                    reply(exchange,200,Project.JSON.writeValueAsBytes(Project.JSON.createObjectNode().put("message","已发送到 AI响铃公众号草稿箱，读回核验通过").put("sha256",hash)),"application/json; charset=utf-8");
                }catch(Exception error){
                    receipt.put("state","needs-review");Files.write(attempt,Project.JSON.writeValueAsBytes(receipt));
                    throw new java.io.IOException("发送未获完整确认，已保留记录并阻止重复发送，请核对草稿箱及回执");
                }
            }catch(Exception error){
                try{String message=error.getMessage();if(message==null||message.contains("access_token")||message.contains("secret"))message="操作失败，请检查本地配置与回执";reply(exchange,400,Project.JSON.writeValueAsBytes(Project.JSON.createObjectNode().put("message",message)),"application/json; charset=utf-8");}catch(Exception ignored){exchange.close();}
            }
        });
        Runtime.getRuntime().addShutdownHook(new Thread(()->server.stop(0)));
        server.start();System.out.println("Java studio: "+origin);
    }
}
