import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** V2 项目往返及修订版本保存。 */
final class Project {
    static final ObjectMapper JSON = new ObjectMapper();
    static final int PROJECT_LIMIT = 64 * 1024 * 1024;
    static String data(byte[] value) { return "data:image/png;base64,"+Base64.getEncoder().encodeToString(value); }
    static byte[] image(String value) throws Exception {
        AiRing.require(value.startsWith("data:image/png;base64,"),"project images must be embedded PNG");
        byte[] bytes=Base64.getDecoder().decode(value.substring(22));
        AiRing.require(bytes.length<=AiRing.LIMIT,"image size limit");return bytes;
    }
    static ObjectNode metadata(Document doc) throws Exception {
        Element meta=doc.selectFirst("meta[name=ai-ring-project]");
        if(meta==null)return JSON.createObjectNode();
        JsonNode value=JSON.readTree(Base64.getDecoder().decode(meta.attr("content")));
        AiRing.require(value.isObject(),"invalid project metadata");return (ObjectNode)value;
    }
    static void exportProject(Path version,Path output) throws Exception {
        Document doc=Jsoup.parse(AiRing.utf8(AiRing.read(version.resolve("article_clean.html"),AiRing.LIMIT)));
        doc.outputSettings().prettyPrint(false);
        Element article=doc.selectFirst("article");if(article==null)article=doc.body();
        int i=1;for(Element img:article.select("img"))img.attr("src",data(AiRing.read(version.resolve("body_"+(i++)+".png"),AiRing.LIMIT)));
        AiRing.require(i==5,"expected four body images");
        ObjectNode project=metadata(doc);project.put("version",2);
        String title=doc.title();if(title.isBlank()&&doc.selectFirst("h1")!=null)title=doc.selectFirst("h1").text();
        project.put("title",title);project.put("body",article.html());
        project.put("cover",data(AiRing.read(version.resolve("cover_2400x1020.png"),AiRing.LIMIT)));
        if(!project.has("account"))project.put("account","AI响铃");
        if(!project.has("author"))project.put("author","AI响铃");
        if(!project.has("showCover"))project.put("showCover",false);
        AiRing.put(output,JSON.writeValueAsBytes(project));
    }
    static Path importProject(Path source,String parent,Path input) throws Exception {return saveProject(source,parent,input,false);}
    static Path createProject(Path source,Path input) throws Exception {return saveProject(source,"-",input,true);}
    private static Path saveProject(Path source,String parent,Path input,boolean initial) throws Exception {
        if(!initial)AiRing.verify(source,parent);
        JsonNode parsed=JSON.readTree(AiRing.read(input,PROJECT_LIMIT));
        AiRing.require(parsed.isObject()&&parsed.path("version").asInt()==2,"expected V2 project");
        ObjectNode project=(ObjectNode)parsed;
        AiRing.require(project.path("title").isTextual()&&!project.path("title").asText().isBlank(),"project title required");
        AiRing.require(project.path("body").isTextual()&&project.path("cover").isTextual(),"project body and cover required");
        Document body=Jsoup.parseBodyFragment(project.path("body").asText());body.outputSettings().prettyPrint(false);
        AiRing.require(body.select("script,iframe,object,embed,form,link,base,style").isEmpty(),"active/embedded project content not supported");
        for(Element el:body.getAllElements())for(var attr:el.attributes())
            AiRing.require(!attr.getKey().toLowerCase(Locale.ROOT).startsWith("on")&&!attr.getKey().equalsIgnoreCase("srcset"),"active image/event attribute not supported");
        var images=body.select("img");AiRing.require(images.size()==4,"expected four project images");
        Map<String,byte[]> assets=new LinkedHashMap<>();assets.put("cover_2400x1020.png",image(project.path("cover").asText()));
        int i=1;for(Element img:images){String name="body_"+(i++)+".png";assets.put(name,image(img.attr("src")));img.attr("src",name);}
        ObjectNode meta=project.deepCopy();meta.remove(List.of("body","cover","mediaId"));
        Document doc=Document.createShell("");doc.outputSettings().prettyPrint(false);doc.title(project.path("title").asText());
        doc.head().appendElement("meta").attr("charset","utf-8");
        doc.head().appendElement("meta").attr("name","ai-ring-project").attr("content",Base64.getEncoder().encodeToString(JSON.writeValueAsBytes(meta)));
        doc.body().appendElement("article").html(body.body().html());
        assets.put("article_clean.html",doc.outerHtml().getBytes(StandardCharsets.UTF_8));
        Path stage=Files.createTempDirectory(source,".project-");
        try{
            Path zip=stage.resolve("revision_FULL.zip");
            try(ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(zip))){for(String name:AiRing.NAMES){ZipEntry entry=new ZipEntry(name);entry.setTime(0);out.putNextEntry(entry);out.write(assets.get(name));out.closeEntry();}}
            String hash=AiRing.sha(AiRing.read(zip,AiRing.LIMIT));
            return AiRing.ingest(source,zip,hash,parent);
        }finally{AiRing.cleanup(stage);}
    }
}
