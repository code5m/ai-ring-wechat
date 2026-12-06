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
        byte[][] project={AiRing.read(initial,Project.PROJECT_LIMIT)};
        String[] selectedParent={parent};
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
            boolean draftWriteStarted=false;
            try{
                AiRing.require(("127.0.0.1:"+port).equals(exchange.getRequestHeaders().getFirst("Host")),"invalid host");
                String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();
                if(path.equals("/")&&method.equals("GET")){reply(exchange,200,page,"text/html; charset=utf-8");return;}
                AiRing.require(token.equals(exchange.getRequestHeaders().getFirst("X-Studio-Token")),"invalid session");
                String requestOrigin=exchange.getRequestHeaders().getFirst("Origin");
                AiRing.require(requestOrigin==null||requestOrigin.equals(origin),"invalid origin");
                if(path.equals("/api/project")&&method.equals("GET")){reply(exchange,200,project[0],"application/json; charset=utf-8");return;}
                if(path.equals("/api/engagement")&&method.equals("POST")){
                    AiRing.require(origin.equals(requestOrigin),"origin required");AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                    JsonNode input=Project.JSON.readTree(AiRing.read(exchange.getRequestBody(),Project.PROJECT_LIMIT));AiRing.require(input!=null&&input.isObject(),"invalid project");
                    reply(exchange,200,Project.JSON.writeValueAsBytes(Engagement.generate(input)),"application/json; charset=utf-8");return;
                }
                if(path.equals("/api/platforms")&&method.equals("GET")){reply(exchange,200,Project.JSON.writeValueAsBytes(Platforms.catalog()),"application/json; charset=utf-8");return;}
                if(path.equals("/api/platforms/export")&&method.equals("POST")){
                    AiRing.require(origin.equals(requestOrigin),"origin required");AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                    JsonNode input=Project.JSON.readTree(AiRing.read(exchange.getRequestBody(),Project.PROJECT_LIMIT));AiRing.require(input!=null&&input.isObject(),"invalid export request");
                    exchange.getResponseHeaders().set("Content-Disposition","attachment; filename=multi-platform.zip");reply(exchange,200,Platforms.export(input),"application/zip");return;
                }
                if(path.equals("/api/send-help")&&method.equals("GET")){reply(exchange,200,Project.JSON.writeValueAsBytes(SendErrors.help()),"application/json; charset=utf-8");return;}
                if(path.equals("/api/images/capabilities")&&method.equals("GET")){reply(exchange,200,Project.JSON.writeValueAsBytes(Images.capabilities()),"application/json; charset=utf-8");return;}
                if(path.startsWith("/api/images/jobs/")&&method.equals("GET")){reply(exchange,200,Project.JSON.writeValueAsBytes(Images.status(path.substring("/api/images/jobs/".length()))),"application/json; charset=utf-8");return;}
                if(path.equals("/api/images")&&method.equals("POST")){
                    AiRing.require(origin.equals(requestOrigin),"origin required");
                    AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                    JsonNode input=Project.JSON.readTree(AiRing.read(exchange.getRequestBody(),16*1024*1024));
                    AiRing.require(input!=null&&input.isObject(),"invalid image request");
                    reply(exchange,202,Project.JSON.writeValueAsBytes(Images.start(input,folder)),"application/json; charset=utf-8");return;
                }
                if(path.equals("/api/library")&&method.equals("GET")){ObjectNode listing=Library.list();var archives=Archive.records(folder);for(JsonNode item:listing.path("items")){JsonNode archived=archives.get(item.path("id").asText());if(archived!=null)((ObjectNode)item).set("archive",archived);}reply(exchange,200,Project.JSON.writeValueAsBytes(listing),"application/json; charset=utf-8");return;}
                if(path.equals("/api/library/archive")&&method.equals("POST")){
                    AiRing.require(origin.equals(requestOrigin),"origin required");
                    AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                    JsonNode selection=Project.JSON.readTree(AiRing.read(exchange.getRequestBody(),4096));
                    AiRing.require(selection!=null&&selection.path("id").asText().matches("[0-9a-f]{64}")&&selection.path("published").isBoolean()&&selection.path("published").asBoolean(),"请确认本篇已经发布");
                    String id=selection.path("id").asText();JsonNode prior=Archive.records(folder).get(id);ObjectNode archivedProject;String archiveParent;
                    if(prior!=null){archivedProject=(ObjectNode)Project.JSON.readTree(AiRing.read(Path.of(prior.path("archive_directory").asText()).resolve("project.json"),Project.PROJECT_LIMIT));archiveParent=prior.path("parent_sha256").asText();}
                    else {Path imported=Library.select(source,folder,id);Path exported=folder.resolve("project-"+UUID.randomUUID()+".json");Project.exportProject(imported,exported);archivedProject=(ObjectNode)Project.JSON.readTree(AiRing.read(exported,Project.PROJECT_LIMIT));archiveParent=imported.getFileName().toString();}
                    archivedProject.put("_libraryId",id);ObjectNode record=prior!=null?((ObjectNode)prior).deepCopy():Archive.save(source,folder,archiveParent,archivedProject);
                    record.put("state","completed").put("published",true).put("completion_basis","user-confirmed-published");record.putObject("publication_confirmation").put("source","user-confirmed").put("note","用户确认已发布，未通过微信发布接口独立核验。列表归档保存已有归档或原稿，不包含编辑器未归档修改。");
                    Files.write(Path.of(record.path("archive_directory").asText()).resolve("record.json"),Project.JSON.writeValueAsBytes(record));
                    reply(exchange,200,Project.JSON.writeValueAsBytes(record),"application/json; charset=utf-8");return;
                }
                if(path.equals("/api/archive")&&method.equals("POST")){
                    AiRing.require(origin.equals(requestOrigin),"origin required");
                    AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                    JsonNode input=Project.JSON.readTree(AiRing.read(exchange.getRequestBody(),Project.PROJECT_LIMIT));AiRing.require(input!=null&&input.isObject(),"invalid project");
                    reply(exchange,200,Project.JSON.writeValueAsBytes(Archive.save(source,folder,selectedParent[0],input)),"application/json; charset=utf-8");return;
                }
                if(path.equals("/api/library/select")&&method.equals("POST")){
                    AiRing.require(origin.equals(requestOrigin),"origin required");
                    AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                    JsonNode selection=Project.JSON.readTree(AiRing.read(exchange.getRequestBody(),4096));
                    AiRing.require(selection!=null&&selection.path("id").asText().matches("[0-9a-f]{64}"),"invalid article ID");
                    Path libraryFolder=Library.entries().get(selection.path("id").asText());
                    AiRing.require(libraryFolder!=null,"稿件不存在，请刷新列表");
                    if(!Library.missing(libraryFolder).isEmpty()){
                        String libraryId=selection.path("id").asText();JsonNode archived=Archive.records(folder).get(libraryId);
                        ObjectNode partial=archived==null?Library.partialProject(libraryId):(ObjectNode)Project.JSON.readTree(AiRing.read(Path.of(archived.path("archive_directory").asText()).resolve("project.json"),Project.PROJECT_LIMIT));
                        partial.put("_libraryId",libraryId);project[0]=Project.JSON.writeValueAsBytes(partial);selectedParent[0]=archived==null?"-":archived.path("parent_sha256").asText();
                        reply(exchange,200,project[0],"application/json; charset=utf-8");return;
                    }
                    Path imported=Library.select(source,folder,selection.path("id").asText());
                    Path exported=folder.resolve("project-"+UUID.randomUUID()+".json");Project.exportProject(imported,exported);
                    ObjectNode selected=(ObjectNode)Project.JSON.readTree(AiRing.read(exported,Project.PROJECT_LIMIT));
                    String libraryId=selection.path("id").asText();JsonNode archived=Archive.records(folder).get(libraryId);
                    if(archived!=null){Path saved=Path.of(archived.path("archive_directory").asText()).resolve("project.json");selected=(ObjectNode)Project.JSON.readTree(AiRing.read(saved,Project.PROJECT_LIMIT));}
                    selected.put("_libraryId",libraryId);byte[] nextProject=Project.JSON.writeValueAsBytes(selected);
                    project[0]=nextProject;selectedParent[0]=archived==null?imported.getFileName().toString():archived.path("parent_sha256").asText();
                    reply(exchange,200,nextProject,"application/json; charset=utf-8");return;
                }
                if(path.equals("/api/package")&&method.equals("POST")){
                    AiRing.require(origin.equals(requestOrigin),"origin required");
                    AiRing.require("application/zip".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"ZIP required");
                    byte[] archive=AiRing.read(exchange.getRequestBody(),AiRing.LIMIT);
                    String hash=AiRing.sha(archive);
                    Path upload=folder.resolve("upload-"+UUID.randomUUID()+"_FULL.zip");
                    AiRing.put(upload,archive);
                    try{
                        Path imported=AiRing.ingest(source,upload,hash,"-");
                        Path exported=folder.resolve("project-"+UUID.randomUUID()+".json");
                        Project.exportProject(imported,exported);
                        byte[] nextProject=AiRing.read(exported,Project.PROJECT_LIMIT);
                        project[0]=nextProject;selectedParent[0]=hash;
                        reply(exchange,200,nextProject,"application/json; charset=utf-8");
                    }finally{Files.deleteIfExists(upload);}
                    return;
                }
                if(!path.equals("/api/draft")||!method.equals("POST")){reply(exchange,404,"{}".getBytes(StandardCharsets.UTF_8),"application/json");return;}
                AiRing.require(origin.equals(requestOrigin),"origin required");
                AiRing.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON required");
                byte[] input=AiRing.read(exchange.getRequestBody(),Project.PROJECT_LIMIT);
                JsonNode parsed=Project.JSON.readTree(input);
                AiRing.require(parsed!=null&&parsed.isObject(),"invalid project");
                AiRing.require(!parsed.path("showCover").asBoolean(),"请关闭将封面作为正文首图；当前稿件协议要求四张正文图片");
                Path edited=folder.resolve("project-"+UUID.randomUUID()+".json");AiRing.put(edited,input);
                Path revision=selectedParent[0].equals("-")?Project.createProject(source,edited):Project.importProject(source,selectedParent[0],edited);
                String hash=revision.getFileName().toString();
                Path attempt=folder.resolve("send-"+hash+".json");
                if(Files.isRegularFile(attempt,LinkOption.NOFOLLOW_LINKS)){
                    JsonNode previous=Project.JSON.readTree(AiRing.read(attempt,1024*1024));
                    if(previous.path("state").asText().equals("readback-verified")){
                        JsonNode proof=Project.JSON.readTree(AiRing.read(Path.of(previous.path("ledger").asText()),1024*1024));
                        AiRing.require(proof.path("sha256").asText().equals(hash)&&proof.path("state").asText().equals("readback-verified")&&!proof.path("media_id").asText().isBlank(),"WECHAT_SEND_NEEDS_REVIEW");
                        Path recovered=Wechat.recover(source,hash,edited,proof.path("media_id").asText());
                        reply(exchange,200,Project.JSON.writeValueAsBytes(Project.JSON.createObjectNode().put("message","这篇修订稿已发送，现已重新读回确认，无需重复发送。请到 AI响铃草稿箱查看。").put("sha256",hash).put("already_sent",true).put("media_id",proof.path("media_id").asText())),"application/json; charset=utf-8");return;
                    }
                    throw new java.io.IOException("WECHAT_SEND_NEEDS_REVIEW");
                }
                Path inventory=Wechat.check(source,hash,true);
                Path duplicate=Wechat.duplicateScan(source,hash,inventory,edited);
                JsonNode scan=Project.JSON.readTree(AiRing.read(duplicate,1024*1024));
                AiRing.require(scan.path("state").asText().equals("no-exact-match"),"草稿箱存在相同标题或原文链接，已停止发送");
                ObjectNode receipt=Project.JSON.createObjectNode().put("state","sending").put("sha256",hash);
                AiRing.put(attempt,Project.JSON.writeValueAsBytes(receipt));
                try{
                    draftWriteStarted=true;
                    Path ledger=Wechat.create(source,hash,edited,inventory,duplicate);
                    receipt.put("state","readback-verified").put("ledger",ledger.toString());
                    Files.write(attempt,Project.JSON.writeValueAsBytes(receipt));
                    reply(exchange,200,Project.JSON.writeValueAsBytes(Project.JSON.createObjectNode().put("message","已发送到 AI响铃公众号草稿箱，读回核验通过").put("sha256",hash)),"application/json; charset=utf-8");
                }catch(Exception error){
                    receipt.put("state","needs-review");Files.write(attempt,Project.JSON.writeValueAsBytes(receipt));
                    throw new java.io.IOException("发送未获完整确认，已保留记录并阻止重复发送，请核对草稿箱及回执");
                }
            }catch(Exception error){
                try{ObjectNode failure=SendErrors.describe(error.getMessage(),draftWriteStarted);if(exchange.getRequestURI().getPath().equals("/api/engagement")&&!failure.path("code").asText().equals("SESSION_EXPIRED")){String detail=error.getMessage();boolean known=detail!=null&&(detail.startsWith("互动提问")||detail.startsWith("模型")||detail.startsWith("日日新")||detail.startsWith("请先填写"));failure.put("code","ENGAGEMENT_FAILED").put("message",known?detail:"互动提问请求未完成，请稍后重试；正文和配图未修改。");}if(exchange.getRequestURI().getPath().equals("/api/library/archive"))failure.put("message","归档失败："+error.getClass().getSimpleName()+" "+error.getMessage());if(exchange.getRequestURI().getPath().startsWith("/api/images")&&!failure.path("code").asText().equals("SESSION_EXPIRED")){failure.put("code","IMAGE_REQUEST_FAILED").put("message","配图请求未提交。"+Images.inputError(error.getMessage()));}reply(exchange,400,Project.JSON.writeValueAsBytes(failure),"application/json; charset=utf-8");}catch(Exception ignored){exchange.close();}
            }
        });
        Runtime.getRuntime().addShutdownHook(new Thread(()->server.stop(0)));
        server.start();System.out.println("Java studio: "+origin);
    }
}
