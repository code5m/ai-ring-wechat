import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.util.Date;
import java.util.concurrent.*;

/** 只读核验公众号身份和草稿读取权限，凭据仅从进程环境读取。 */
final class Wechat {
    static final String BASE="https://api.weixin.qq.com/cgi-bin/";
    static byte[] coverJpeg(Path png) throws Exception {
        BufferedImage source=ImageIO.read(png.toFile());AiRing.require(source!=null,"WECHAT_COVER_IMAGE_INVALID");BufferedImage image=new BufferedImage(300,128,BufferedImage.TYPE_INT_RGB);var graphics=image.createGraphics();graphics.drawImage(source,0,0,300,128,java.awt.Color.WHITE,null);graphics.dispose();
        for(float quality=0.9f;quality>=0.2f;quality-=0.1f){ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageWriter writer=ImageIO.getImageWritersByFormatName("jpeg").next();try(ImageOutputStream output=ImageIO.createImageOutputStream(bytes)){writer.setOutput(output);ImageWriteParam param=writer.getDefaultWriteParam();param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);param.setCompressionQuality(quality);writer.write(null,new javax.imageio.IIOImage(image,null,null),param);}finally{writer.dispose();}if(bytes.size()<=64*1024)return bytes.toByteArray();}
        throw new IOException("WECHAT_COVER_TOO_LARGE");
    }
    static JsonNode request(String route,JsonNode payload,String token) throws Exception {
        HttpsURLConnection connection=Download.connection(URI.create(BASE+route+(token.isEmpty()?"":"?access_token="+URLEncoder.encode(token,StandardCharsets.UTF_8))));
        ExecutorService worker=Executors.newSingleThreadExecutor(task->{Thread thread=new Thread(task,"wechat-check");thread.setDaemon(true);return thread;});
        Future<byte[]> result=worker.submit(()->{
            if(payload!=null){connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setRequestProperty("Content-Type","application/json");byte[] data=Project.JSON.writeValueAsBytes(payload);connection.setFixedLengthStreamingMode(data.length);try(OutputStream out=connection.getOutputStream()){out.write(data);}}
            AiRing.require(connection.getResponseCode()==200,"WECHAT_HTTP_FAILED");
            try(InputStream input=connection.getInputStream()){return AiRing.read(input,2*1024*1024);}
        });
        byte[] bytes;
        try{bytes=result.get(30,TimeUnit.SECONDS);}catch(Exception e){result.cancel(true);throw new IOException("WECHAT_TRANSPORT_FAILED");}
        finally{connection.disconnect();worker.shutdownNow();}
        JsonNode response;
        try{response=Project.JSON.readTree(bytes);}catch(Exception e){throw new IOException("WECHAT_RESPONSE_INVALID");}
        AiRing.require(response!=null&&response.isObject(),"WECHAT_RESPONSE_INVALID");
        AiRing.require(!response.has("errcode")||response.path("errcode").isIntegralNumber(),"WECHAT_RESPONSE_INVALID");
        if(response.path("errcode").asLong()==40164){java.util.regex.Matcher ip=java.util.regex.Pattern.compile("(?<![0-9.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9.])").matcher(response.path("errmsg").asText());throw new IOException("WECHAT_IP_NOT_WHITELISTED"+(ip.find()?":"+ip.group():""));}
        if(response.path("errcode").asLong()!=0)throw new IOException("WECHAT_API_"+response.path("errcode").asLong());
        return response;
    }
    static JsonNode multipart(String route,String token,String name,String filename,String mime,byte[] bytes) throws Exception {
        HttpsURLConnection c=Download.connection(URI.create(BASE+route+"?access_token="+URLEncoder.encode(token,StandardCharsets.UTF_8)));String boundary="----airing"+System.nanoTime();c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
        try(OutputStream out=c.getOutputStream()){out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+name+"\"; filename=\""+filename+"\"\r\nContent-Type: "+mime+"\r\n\r\n").getBytes(StandardCharsets.UTF_8));out.write(bytes);out.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));}
        AiRing.require(c.getResponseCode()==200,"WECHAT_HTTP_FAILED");JsonNode result=Project.JSON.readTree(AiRing.read(c.getInputStream(),2*1024*1024));c.disconnect();AiRing.require(result.isObject()&&(!result.has("errcode")||result.path("errcode").asLong()==0),"WECHAT_UPLOAD_FAILED");return result;
    }
    static Path check(Path source,String hash,boolean inventory) throws Exception {
        AiRing.verify(source,hash);
        String appId=System.getenv("WECHAT_APP_ID"),secret=System.getenv("WECHAT_APP_SECRET");
        AiRing.require(appId!=null&&appId.matches("wx[0-9a-fA-F]{16}")&&secret!=null&&!secret.isBlank(),"WECHAT_ACCOUNT_NOT_CONFIGURED");
        ObjectNode auth=Project.JSON.createObjectNode();auth.put("grant_type","client_credential");auth.put("appid",appId);auth.put("secret",secret);auth.put("force_refresh",false);
        JsonNode tokenResponse=request("stable_token",auth,"");String token=tokenResponse.path("access_token").asText();
        AiRing.require(tokenResponse.path("access_token").isTextual()&&!token.isBlank()&&token.length()<4096,"WECHAT_TOKEN_INVALID");
        JsonNode count=request("draft/count",null,token);
        AiRing.require(count.path("total_count").isIntegralNumber()&&count.path("total_count").asLong()>=0,"WECHAT_COUNT_INVALID");
        JsonNode profile=request("account/getaccountbasicinfo",null,token);
        String name=profile.has("nickname")?profile.path("nickname").asText():profile.path("nick_name").asText();
        AiRing.require(name.trim().equals("AI响铃")||name.trim().equals("AI 响铃"),"WECHAT_ACCOUNT_MISMATCH_OR_UNCONFIRMED");
        ObjectNode receipt=Project.JSON.createObjectNode();receipt.put("schema",1);receipt.put("mode","live");receipt.put("state","wechat-read-verified");
        receipt.put("sha256",hash);receipt.put("account","AI响铃");receipt.put("account_sha256",AiRing.sha(appId.getBytes(StandardCharsets.UTF_8)));
        receipt.put("draft_count",count.path("total_count").asLong());receipt.put("checked_at",new Date().getTime());receipt.put("write_performed",false);
        if(inventory){
            long total=count.path("total_count").asLong();AiRing.require(total<=2000,"WECHAT_SCAN_LIMIT");
            var items=receipt.putArray("drafts");var seen=new java.util.HashSet<String>();
            while(items.size()<total){
                ObjectNode query=Project.JSON.createObjectNode();query.put("offset",items.size());query.put("count",20);query.put("no_content",0);
                JsonNode page=request("draft/batchget",query,token),batch=page.path("item");
                AiRing.require(page.path("total_count").isIntegralNumber()&&page.path("total_count").asLong()==total&&batch.isArray()&&batch.size()>0&&batch.size()<=20&&page.path("item_count").isIntegralNumber()&&page.path("item_count").asInt()==batch.size()&&items.size()+batch.size()<=total,"WECHAT_SCAN_INCOMPLETE_OR_CHANGED");
                for(JsonNode item:batch){
                    String id=item.path("media_id").asText();JsonNode articles=item.path("content").path("news_item");
                    AiRing.require(item.path("media_id").isTextual()&&!id.isBlank()&&seen.add(id)&&articles.isArray()&&!articles.isEmpty(),"WECHAT_SCAN_ITEM_INVALID");
                    for(JsonNode article:articles)AiRing.require(article.path("title").isTextual()&&article.path("content").isTextual(),"WECHAT_SCAN_ARTICLE_INVALID");
                    items.add(item);
                }
            }
            JsonNode after=request("draft/count",null,token);
            AiRing.require(after.path("total_count").isIntegralNumber()&&after.path("total_count").asLong()==total,"WECHAT_SCAN_INCOMPLETE_OR_CHANGED");
            receipt.put("state","wechat-inventory-read");receipt.put("duplicate_verdict","not_evaluated");
        }
        Path folder=AiRing.dir(AiRing.dir(source.resolve("wechat-checks"),true).resolve(hash),true);
        Path output=folder.resolve("check-"+new Date().getTime()+"-"+System.nanoTime()+".json");AiRing.put(output,Project.JSON.writeValueAsBytes(receipt));return output;
    }
    static Path duplicateScan(Path source,String hash,Path inventory,Path project) throws Exception {
        AiRing.verify(source,hash); JsonNode inv=Project.JSON.readTree(AiRing.read(inventory,32*1024*1024)), p=Project.JSON.readTree(AiRing.read(project,Project.PROJECT_LIMIT));
        AiRing.require(inv.path("sha256").asText().equals(hash)&&inv.path("state").asText().equals("wechat-inventory-read"),"WECHAT_INVENTORY_INVALID");
        String title=p.path("title").asText().trim(), url=p.path("sourceUrl").asText().trim(); var matches=Project.JSON.createArrayNode();
        for(JsonNode item:inv.path("drafts")) for(JsonNode article:item.path("content").path("news_item")) {
            String reason=""; if(!title.isEmpty()&&title.equals(article.path("title").asText().trim()))reason="title";
            if(!url.isEmpty()&&url.equals(article.path("content_source_url").asText().trim()))reason=reason.isEmpty()?"source_url":"title_and_source_url";
            if(!reason.isEmpty()){ObjectNode m=matches.addObject();m.put("media_id",item.path("media_id").asText());m.put("title",article.path("title").asText());m.put("reason",reason);}
        }
        ObjectNode out=Project.JSON.createObjectNode();out.put("schema",1);out.put("state",matches.isEmpty()?"no-exact-match":"duplicate-candidates");out.put("sha256",hash);out.put("scanned_inventory",inventory.toString());out.set("matches",matches);out.put("write_performed",false);
        Path folder=AiRing.dir(AiRing.dir(source.resolve("wechat-checks"),true).resolve(hash),true), output=folder.resolve("duplicate-"+new Date().getTime()+"-"+System.nanoTime()+".json");AiRing.put(output,Project.JSON.writeValueAsBytes(out));return output;
    }
    static Path intent(Path source,String hash,Path project) throws Exception {
        AiRing.verify(source,hash);JsonNode p=Project.JSON.readTree(AiRing.read(project,Project.PROJECT_LIMIT));AiRing.require(p.path("title").isTextual()&&!p.path("title").asText().isBlank(),"WECHAT_DRAFT_INPUT_INVALID");
        ObjectNode out=Project.JSON.createObjectNode();out.put("schema",1);out.put("state","pending");out.put("sha256",hash);out.put("title",p.path("title").asText());out.put("created_at",new Date().getTime());out.put("write_performed",false);out.put("outcome_unknown",false);
        Path dir=AiRing.dir(source.resolve("wechat-ledger"),true), f=dir.resolve("intent-"+new Date().getTime()+"-"+System.nanoTime()+".json");AiRing.put(f,Project.JSON.writeValueAsBytes(out));return f;
    }
    static Path create(Path source,String hash,Path project,Path inventory,Path duplicate) throws Exception {
        Path version=AiRing.verify(source,hash);JsonNode inv=Project.JSON.readTree(AiRing.read(inventory,32*1024*1024)), dup=Project.JSON.readTree(AiRing.read(duplicate,1024*1024)), p=Project.JSON.readTree(AiRing.read(project,Project.PROJECT_LIMIT));
        AiRing.require(inv.path("sha256").asText().equals(hash)&&inv.path("state").asText().equals("wechat-inventory-read")&&new Date().getTime()-inv.path("checked_at").asLong()<=300000&&dup.path("sha256").asText().equals(hash)&&dup.path("state").asText().equals("no-exact-match"),"WECHAT_WRITE_PREREQUISITES_FAILED");
        String appId=System.getenv("WECHAT_APP_ID"),secret=System.getenv("WECHAT_APP_SECRET");AiRing.require(appId!=null&&secret!=null&&!secret.isBlank(),"WECHAT_ACCOUNT_NOT_CONFIGURED");ObjectNode auth=Project.JSON.createObjectNode();auth.put("grant_type","client_credential");auth.put("appid",appId);auth.put("secret",secret);String token=request("stable_token",auth,"").path("access_token").asText();AiRing.require(!token.isBlank(),"WECHAT_TOKEN_INVALID");
        Path dir=AiRing.dir(source.resolve("wechat-ledger"),true);ObjectNode pending=Project.JSON.createObjectNode();pending.put("schema",1);pending.put("state","writing");pending.put("sha256",hash);pending.put("title",p.path("title").asText());pending.put("write_performed",false);pending.put("outcome_unknown",false);Path ledger=dir.resolve("write-"+new Date().getTime()+".json");AiRing.put(ledger,Project.JSON.writeValueAsBytes(pending));
        byte[] cover=coverJpeg(version.resolve("cover_2400x1020.png"));String coverId=multipart("material/add_material",token,"media","cover.jpg","image/jpeg",cover).path("media_id").asText();AiRing.require(!coverId.isBlank(),"WECHAT_COVER_MEDIA_ID_MISSING");
        String html=Files.readString(version.resolve("article_clean.html"));for(int i=1;i<=4;i++){JsonNode r=multipart("media/uploadimg",token,"media","body"+i+".png","image/png",Files.readAllBytes(version.resolve("body_"+i+".png")));String url=r.path("url").asText();AiRing.require(url.startsWith("http://")||url.startsWith("https://"),"WECHAT_BODY_IMAGE_URL_MISSING");html=html.replace("body_"+i+".png",url);}
        ObjectNode article=Project.JSON.createObjectNode();article.put("article_type","news");article.put("title",p.path("title").asText());article.put("author",p.path("author").asText("AI响铃"));article.put("digest",p.path("summary").asText());article.put("content",html);article.put("thumb_media_id",coverId);article.put("content_source_url",p.path("sourceUrl").asText());article.put("need_open_comment",p.path("commentFlag").asBoolean()?1:0);article.put("only_fans_can_comment",p.path("commentFlag").asBoolean()&&p.path("fanFlag").asBoolean()?1:0);ObjectNode payload=Project.JSON.createObjectNode();payload.putArray("articles").add(article);
        JsonNode added;try{added=request("draft/add",payload,token);}catch(Exception e){pending.put("state","outcome-unknown");pending.put("outcome_unknown",true);Files.write(ledger,Project.JSON.writeValueAsBytes(pending));throw new IOException("WECHAT_DRAFT_OUTCOME_UNKNOWN_NO_AUTO_RETRY");}
        String media=added.path("media_id").asText();AiRing.require(!media.isBlank(),"WECHAT_DRAFT_MEDIA_ID_MISSING");pending.put("state","created-readback-pending");pending.put("media_id",media);pending.put("write_performed",true);Files.write(ledger,Project.JSON.writeValueAsBytes(pending));JsonNode readback=request("draft/get",Project.JSON.createObjectNode().put("media_id",media),token);JsonNode rb=readback.path("news_item").path(0);String returned=rb.path("content").asText();AiRing.require(rb.path("title").asText().equals(p.path("title").asText())&&rb.path("thumb_media_id").asText().equals(coverId)&&!returned.isBlank()&&returned.split("https?://",-1).length>=5,"WECHAT_DRAFT_READBACK_MISMATCH");pending.put("state","readback-verified");pending.put("media_id",media);pending.put("write_performed",true);Files.write(ledger,Project.JSON.writeValueAsBytes(pending));return ledger;
    }
    static Path recover(Path source,String hash,Path project,String media) throws Exception {
        AiRing.verify(source,hash);String appId=System.getenv("WECHAT_APP_ID"),secret=System.getenv("WECHAT_APP_SECRET");AiRing.require(appId!=null&&secret!=null&&!secret.isBlank(),"WECHAT_ACCOUNT_NOT_CONFIGURED");ObjectNode auth=Project.JSON.createObjectNode();auth.put("grant_type","client_credential");auth.put("appid",appId);auth.put("secret",secret);String token=request("stable_token",auth,"").path("access_token").asText();JsonNode p=Project.JSON.readTree(AiRing.read(project,Project.PROJECT_LIMIT)), rb=request("draft/get",Project.JSON.createObjectNode().put("media_id",media),token).path("news_item").path(0);AiRing.require(rb.path("title").asText().equals(p.path("title").asText())&&rb.path("content").isTextual()&&!rb.path("content").asText().isBlank(),"WECHAT_DRAFT_READBACK_MISMATCH");ObjectNode out=Project.JSON.createObjectNode();out.put("schema",1);out.put("state","recovered-readback-verified");out.put("sha256",hash);out.put("media_id",media);out.put("write_performed",true);Path f=AiRing.dir(source.resolve("wechat-ledger"),true).resolve("recovery-"+new Date().getTime()+".json");AiRing.put(f,Project.JSON.writeValueAsBytes(out));return f;
    }
}
