import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jsoup.Jsoup;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** 固定目录稿件盘点与只读导入；在工作区生成独立快照。 */
final class Library {
    static Path root(){String configured=System.getenv("AIRING_ARTICLE_DIR");return Path.of(configured==null?System.getProperty("user.home")+"/桌面/01_AI响铃公众号/dot文章":configured).toAbsolutePath().normalize();}
    static Map<String,Path> entries() throws Exception {
        Path root=root();AiRing.require(Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS),"稿件目录不存在："+root);
        Map<String,Path> result=new LinkedHashMap<>();
        try(var files=Files.walk(root,6)){
            for(Path file:files.filter(p->Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&(p.getFileName().toString().equals("article_clean.html")||p.getFileName().toString().equals("article.md"))).sorted(Comparator.reverseOrder()).limit(1000).toList()){
                Path folder=file.getParent();String relative=root.relativize(folder).toString();
                result.put(AiRing.sha(relative.getBytes(java.nio.charset.StandardCharsets.UTF_8)),folder);
            }
        }
        return result;
    }
    static List<String> missing(Path folder){List<String> result=new ArrayList<>();for(String name:AiRing.NAMES)if(!Files.isRegularFile(folder.resolve(name),LinkOption.NOFOLLOW_LINKS))result.add(name);return result;}
    static ObjectNode list() throws Exception {
        ObjectNode result=Project.JSON.createObjectNode().put("directory",root().toString());ArrayNode items=result.putArray("items");
        for(var entry:entries().entrySet()){
            Path folder=entry.getValue();String title=folder.getFileName().toString();
            if(Files.isRegularFile(folder.resolve("article_clean.html"),LinkOption.NOFOLLOW_LINKS)){
                String parsed=Jsoup.parse(AiRing.utf8(AiRing.read(folder.resolve("article_clean.html"),AiRing.LIMIT))).title();if(!parsed.isBlank())title=parsed;
            }
            ObjectNode item=items.addObject().put("id",entry.getKey()).put("title",title).put("path",root().relativize(folder).toString()).put("complete",missing(folder).isEmpty());
            ArrayNode absent=item.putArray("missing");missing(folder).forEach(absent::add);
        }
        return result;
    }
    static ObjectNode partialProject(String id) throws Exception {
        Path folder=entries().get(id);AiRing.require(folder!=null,"稿件不存在，请刷新列表");
        ObjectNode project=Project.JSON.createObjectNode().put("version",2).put("account","AI响铃").put("author","AI响铃").put("showCover",false).put("_partialSource",true).put("_libraryId",id);
        Path html=folder.resolve("article_clean.html");String title=folder.getFileName().toString();
        if(Files.isRegularFile(html,LinkOption.NOFOLLOW_LINKS)){
            var document=Jsoup.parse(AiRing.utf8(AiRing.read(html,AiRing.LIMIT)));if(!document.title().isBlank())title=document.title();
            var article=document.selectFirst("article");if(article==null)article=document.body();
            int index=0;for(var image:article.select("img")){index++;String embedded=localImage(folder,image.attr("src"));if(embedded.isBlank())image.replaceWith(new org.jsoup.nodes.Element("p").text("【待补正文图 "+index+"】"));else image.attr("src",embedded).attr("alt",image.attr("alt")+" | AI响铃正文图 "+index);}
            project.put("body",article.html());
        }else{
            String markdown=AiRing.utf8(AiRing.read(folder.resolve("article.md"),AiRing.LIMIT));
            var heading=java.util.regex.Pattern.compile("(?m)^# +(.+)$").matcher(markdown);if(heading.find())title=heading.group(1).trim();
            var matcher=java.util.regex.Pattern.compile("!\\[([^\\]]*)\\]\\(([^)]+)\\)").matcher(markdown);StringBuffer rewritten=new StringBuffer();int index=0;
            while(matcher.find()){index++;String embedded=localImage(folder,matcher.group(2));String replacement=embedded.isBlank()?"【待补正文图 "+index+"】":"!["+matcher.group(1)+" | AI响铃正文图 "+index+"]("+embedded+")";matcher.appendReplacement(rewritten,java.util.regex.Matcher.quoteReplacement(replacement));}matcher.appendTail(rewritten);
            project.put("_markdown",rewritten.toString());project.put("body",new org.jsoup.nodes.Element("p").text(markdown).outerHtml());
        }
        String cover=localImage(folder,"cover_2400x1020.png");project.put("cover",cover).put("title",title);
        ArrayNode missing=project.putArray("_missingAssets");for(String name:missing(folder))missing.add(name);return project;
    }
    static String localImage(Path folder,String reference) throws Exception {
        if(reference.startsWith("data:image/png;base64,"))return reference;
        Path candidate;try{candidate=folder.resolve(reference).normalize();}catch(Exception invalid){return "";}
        if(!candidate.startsWith(folder)||!Files.isRegularFile(candidate,LinkOption.NOFOLLOW_LINKS))return "";
        if(!candidate.toRealPath().startsWith(folder.toRealPath()))return "";
        byte[] bytes=AiRing.read(candidate,10*1024*1024);if(bytes.length<8||bytes[0]!=(byte)137||bytes[1]!=80||bytes[2]!=78||bytes[3]!=71)return "";return Project.data(bytes);
    }
    static Path select(Path source,Path workspace,String id) throws Exception {
        Path folder=entries().get(id);AiRing.require(folder!=null,"稿件不存在，请刷新列表");AiRing.require(missing(folder).isEmpty(),"稿件素材不完整，暂不能载入发送流程");
        Path archive=workspace.resolve("library-"+UUID.randomUUID()+"_FULL.zip");
        try{
            try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(archive,StandardOpenOption.CREATE_NEW))){
                List<String> names=new ArrayList<>(Arrays.asList(AiRing.NAMES));for(String name:AiRing.ATTACHMENTS)if(Files.isRegularFile(folder.resolve(name),LinkOption.NOFOLLOW_LINKS))names.add(name);
                int total=0;for(String name:names){byte[] data=AiRing.read(folder.resolve(name),AiRing.LIMIT-total);total+=data.length;ZipEntry item=new ZipEntry(name);item.setTime(0);zip.putNextEntry(item);zip.write(data);zip.closeEntry();}
            }
            String hash=AiRing.sha(AiRing.read(archive,AiRing.LIMIT));return AiRing.ingest(source,archive,hash,"-");
        }finally{Files.deleteIfExists(archive);}
    }
}
