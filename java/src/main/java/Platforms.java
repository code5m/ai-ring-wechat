import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import java.nio.charset.StandardCharsets;

/** 多平台交付包；明确区分微信直连与其他平台的人工发布入口。 */
final class Platforms {
    static final String[][] ITEMS={
        {"wechat","微信公众号","https://mp.weixin.qq.com/","微信富文本，已接入草稿 API"},
        {"zhihu","知乎","https://www.zhihu.com/creator","长文与来源，建议人工复核问题归属"},
        {"xiaohongshu","小红书","https://creator.xiaohongshu.com/","提供短版摘要与配图，发布前核对平台限制"},
        {"toutiao","今日头条","https://mp.toutiao.com/","图文正文与封面，后台最终预览"},
        {"baijia","百家号","https://baijiahao.baidu.com/","图文正文与来源，后台最终预览"},
        {"penguin","企鹅号","https://om.qq.com/","图文正文与配图，后台最终预览"},
        {"sohu","搜狐号","https://mp.sohu.com/","图文正文与来源，后台最终预览"},
        {"netease","网易号","https://mp.163.com/","图文正文与封面，后台最终预览"},
        {"weibo","微博","https://weibo.com/","短版摘要与配图，可转长文"},
        {"bilibili","B站专栏","https://member.bilibili.com/","专栏正文与配图，人工选择内容类型"},
        {"csdn","CSDN","https://mp.csdn.net/","Markdown 正文与本地素材"},
        {"juejin","掘金","https://juejin.cn/editor/drafts/new","Markdown 正文与本地素材"},
        {"jianshu","简书","https://www.jianshu.com/writer","Markdown 正文与本地素材"},
        {"custom","其他平台（通用）","","通用 HTML、Markdown 和素材，手动发布"}
    };
    static ArrayNode catalog(){ArrayNode result=Project.JSON.createArrayNode();for(String[] item:ITEMS)result.addObject().put("id",item[0]).put("name",item[1]).put("url",item[2]).put("note",item[3]).put("mode",item[0].equals("wechat")?"draft-api":"manual").put("status",item[0].equals("wechat")?"草稿直连已接入":"适配与导出可用，需到后台发布");return result;}
    static String markdown(Element element){StringBuilder result=new StringBuilder();for(var node:element.childNodes()){
        if(node instanceof org.jsoup.nodes.TextNode text){result.append(text.text());continue;}
        if(!(node instanceof Element child))continue;String inner=markdown(child),tag=child.tagName();
        if(tag.matches("h[1-6]"))result.append("\n\n").append("#".repeat(Integer.parseInt(tag.substring(1)))).append(" ").append(inner).append("\n\n");
        else if(tag.equals("img"))result.append("\n\n![").append(child.attr("alt").replace("]","")).append("](").append(child.attr("src")).append(")\n\n");
        else if(tag.equals("a"))result.append('[').append(inner).append("](").append(child.attr("href")).append(')');
        else if(tag.equals("strong")||tag.equals("b"))result.append("**").append(inner).append("**");
        else if(tag.equals("li"))result.append("\n- ").append(inner);
        else if(tag.equals("br"))result.append('\n');
        else if(Set.of("p","section","div","blockquote","ul","ol","pre","table","tr").contains(tag))result.append("\n\n").append(inner).append("\n\n");
        else result.append(inner);
    }return result.toString();}
    static void put(ZipOutputStream zip,String name,byte[] bytes) throws Exception {zip.putNextEntry(new ZipEntry(name));zip.write(bytes);zip.closeEntry();}
    static byte[] export(JsonNode request) throws Exception {
        JsonNode project=request.path("project"),selected=request.path("platforms");AiRing.require(selected.isArray()&&!selected.isEmpty()&&selected.size()<=ITEMS.length,"请至少选择一个发布平台");
        Set<String> names=new LinkedHashSet<>();for(JsonNode item:selected){String id=item.asText();AiRing.require(Arrays.stream(ITEMS).anyMatch(x->x[0].equals(id)),"未知平台");names.add(id);}
        String title=project.path("title").asText();AiRing.require(!title.isBlank(),"文章标题不能为空");var doc=Jsoup.parseBodyFragment(project.path("body").asText());doc.select("script,iframe,object,embed,form,link,base,style").remove();
        for(Element element:doc.getAllElements()){for(var attr:new ArrayList<>(element.attributes().asList()))if(attr.getKey().toLowerCase(Locale.ROOT).startsWith("on"))element.removeAttr(attr.getKey());if(element.hasAttr("href")&&!element.attr("href").matches("https?://.*"))element.removeAttr("href");}
        Map<String,byte[]> assets=new LinkedHashMap<>();int index=0,total=0;for(Element image:doc.select("img")){String src=image.attr("src");AiRing.require(src.startsWith("data:image/png;base64,"),"请先将正文图片适配为本地 PNG，再导出平台素材包");String name="images/body-"+(++index)+".png";byte[] data=Project.image(src);total+=data.length;AiRing.require(total<=AiRing.LIMIT,"导出素材超过 32 MiB");assets.put(name,data);image.attr("src",name);}
        String cover=project.path("cover").asText();if(!cover.isBlank()){byte[] data=Project.image(cover);total+=data.length;AiRing.require(total<=AiRing.LIMIT,"导出素材超过 32 MiB");assets.put("images/cover.png",data);}
        String bodyMarkdown=markdown(doc.body()).replaceAll("\\n{3,}","\n\n").trim(),plain=doc.body().text(),summary=project.path("summary").asText();if(summary.isBlank())summary=plain.substring(0,Math.min(plain.length(),220));
        String html="<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>"+new Element("span").text(title).html()+"</title><body>"+doc.body().html()+"</body></html>";
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(ZipOutputStream zip=new ZipOutputStream(bytes)){
            put(zip,"README.txt",("多平台发布交付包\n此包不是发布回执，未向任何平台自动发布。\n先解压，按 platform-plan.json 中的入口进入后台。上传 images 图片后，使用 HTML 或 Markdown 正文，检查标题、封面、图片、来源及互动问题，再确认发布。\n短版是摘要建议，不能替代完整事实和来源。\n").getBytes(StandardCharsets.UTF_8));
            ArrayNode plan=Project.JSON.createArrayNode();for(String id:names)for(String[] item:ITEMS)if(item[0].equals(id))plan.addObject().put("id",id).put("platform",item[1]).put("url",item[2]).put("state","prepared-not-published").put("note",item[3]);
            for(String id:names){boolean shortForm=id.equals("xiaohongshu")||id.equals("weibo");String adapted=shortForm?title+"\n\n"+summary+"\n\n正文及核查来源请参考完整稿，发布前核对表述与平台限制。":"# "+title+"\n\n"+bodyMarkdown.replace("](images/", "](../images/");put(zip,"platforms/"+id+".md",adapted.getBytes(StandardCharsets.UTF_8));}
            put(zip,"platform-plan.json",Project.JSON.writeValueAsBytes(plan));put(zip,"title.txt",title.getBytes(StandardCharsets.UTF_8));put(zip,"article.md",("# "+title+"\n\n"+bodyMarkdown).getBytes(StandardCharsets.UTF_8));put(zip,"article.html",html.getBytes(StandardCharsets.UTF_8));put(zip,"short-version.txt",(title+"\n\n"+summary+"\n\n完整正文与来源见 article.md；发布前请人工核对。").getBytes(StandardCharsets.UTF_8));for(var asset:assets.entrySet())put(zip,asset.getKey(),asset.getValue());
        }return bytes.toByteArray();
    }
}
