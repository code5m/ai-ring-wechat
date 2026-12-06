import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.net.URI;
import javax.net.ssl.HttpsURLConnection;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 日日新单通道图片任务；使用官方无水印生成参数，原素材不覆盖。 */
final class Images {
    static final AtomicBoolean BUSY=new AtomicBoolean();
    static final Map<String,Job> JOBS=new ConcurrentHashMap<>();
    static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"sensenova-images");t.setDaemon(true);return t;});
    static final class Job {volatile String state="queued",error="";volatile int completed;volatile ObjectNode images=Project.JSON.createObjectNode();int total;}
    static String key(){return System.getenv("SENSENOVA_API_KEY");}
    static String model(){return System.getenv().getOrDefault("SENSENOVA_IMAGE_MODEL","sensenova-u1.5-lite");}
    static ObjectNode capabilities(){return Project.JSON.createObjectNode().put("configured",key()!=null&&!key().isBlank()).put("provider","日日新").put("model",model()).put("watermark",false).put("busy",BUSY.get());}
    static byte[] png(byte[] input,String target) throws Exception {
        try(var stream=ImageIO.createImageInputStream(new ByteArrayInputStream(input))){
            var readers=ImageIO.getImageReaders(stream);AiRing.require(readers.hasNext(),"图片无法解码");var reader=readers.next();
            BufferedImage image;try{reader.setInput(stream);AiRing.require((long)reader.getWidth(0)*reader.getHeight(0)<=24000000,"图片像素过大");image=reader.read(0);}finally{reader.dispose();}
            int width=target.equals("cover")?2400:1600,height=target.equals("cover")?1020:900;
            BufferedImage output=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);var g=output.createGraphics();
            g.setColor(new java.awt.Color(image.getRGB(0,0)));g.fillRect(0,0,width,height);g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            double scale=Math.min((double)width/image.getWidth(),(double)height/image.getHeight());int w=(int)(image.getWidth()*scale),h=(int)(image.getHeight()*scale);g.drawImage(image,(width-w)/2,(height-h)/2,w,h,null);g.dispose();
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageIO.write(output,"png",bytes);return bytes.toByteArray();
        }
    }
    static byte[] generate(String prompt,String reference) throws Exception {
        String base=System.getenv().getOrDefault("SENSENOVA_BASE_URL","https://token.sensenova.cn/v1").replaceAll("/+$","");
        URI uri=URI.create(base+(reference.isEmpty()?"/images/generations":"/images/edits"));
        AiRing.require("https".equals(uri.getScheme())&&uri.getUserInfo()==null,"日日新接口必须为 HTTPS");
        ObjectNode payload=Project.JSON.createObjectNode().put("model",model()).put("prompt",prompt).put("n",1).put("size",reference.isEmpty()?"1024x1024":"auto").put("watermark",false).put("prompt_extend",true).put("response_format","b64_json");
        if(!reference.isEmpty())payload.putArray("images").addObject().put("image_url",reference);
        HttpsURLConnection connection=(HttpsURLConnection)uri.toURL().openConnection();connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(20000);connection.setReadTimeout(240000);connection.setRequestMethod("POST");connection.setDoOutput(true);connection.setRequestProperty("Authorization","Bearer "+key());connection.setRequestProperty("Content-Type","application/json");
        try{
            byte[] request=Project.JSON.writeValueAsBytes(payload);connection.setFixedLengthStreamingMode(request.length);try(var output=connection.getOutputStream()){output.write(request);}
            int status=connection.getResponseCode();AiRing.require(status==200,"日日新请求失败，HTTP "+status+"；未自动重试，请稍后检查额度或配置");
            JsonNode result;try(var input=connection.getInputStream()){result=Project.JSON.readTree(AiRing.read(input,24*1024*1024));}
            String encoded=result.path("data").path(0).path("b64_json").asText();
            AiRing.require(!encoded.isBlank(),"日日新未返回 Base64 图片，本次结果未应用");
            byte[] image=Base64.getDecoder().decode(encoded);AiRing.require(image.length<=16*1024*1024,"生成图片过大");return image;
        }finally{connection.disconnect();}
    }
    static String inputError(String raw){
        if(raw==null)return "请检查本地服务后重新操作。";
        for(String allowed:new String[]{"已有图片任务进行中，请等待完成","图片目标或操作无效","请填写不超过 6000 字的图片要求","修改时请选择一张图片","修改参考图必须为 10 MiB 内的 PNG","没有可生成的缺失图片","补图位置无效","图片任务不存在或服务已重启"})if(raw.equals(allowed))return raw;
        return "请检查本地模型配置、图片格式和请求大小后重试；本次未修改文章。";
    }
    static ObjectNode start(JsonNode input,Path folder) throws Exception {
        AiRing.require(key()!=null&&!key().isBlank(),"日日新尚未配置，请设置本地 SENSENOVA_API_KEY");
        String target=input.path("target").asText(),mode=input.path("mode").asText(),prompt=input.path("prompt").asText().trim(),reference=input.path("reference").asText();
        AiRing.require(target.matches("cover|body[1-4]|all|missing")&&(mode.equals("generate")||mode.equals("edit")),"图片目标或操作无效");
        AiRing.require(!prompt.isBlank()&&prompt.length()<=6000,"请填写不超过 6000 字的图片要求");
        if(mode.equals("edit")){AiRing.require(!target.equals("all")&&!target.equals("missing"),"修改时请选择一张图片");AiRing.require(reference.startsWith("data:image/png;base64,")&&reference.length()<=14*1024*1024,"修改参考图必须为 10 MiB 内的 PNG");Project.image(reference);}
        else reference="";
        
        String id=UUID.randomUUID().toString();Job job=new Job();List<String> targets=target.equals("all")?List.of("cover","body1","body2","body3","body4"):List.of(target);if(target.equals("missing")){List<String> requested=new ArrayList<>();for(JsonNode item:input.path("targets")){String value=item.asText();AiRing.require(value.matches("cover|body[1-4]")&&!requested.contains(value),"补图位置无效");requested.add(value);}AiRing.require(!requested.isEmpty()&&requested.size()<=5,"没有可生成的缺失图片");targets=List.copyOf(requested);}
        AiRing.require(BUSY.compareAndSet(false,true),"已有图片任务进行中，请等待完成");
        job.total=targets.size();
        final List<String> jobTargets=targets;
        if(JOBS.size()>=8)JOBS.entrySet().removeIf(e->!e.getValue().state.equals("running")&&!e.getValue().state.equals("queued"));JOBS.put(id,job);
        final String ref=reference;
        WORKER.submit(()->{
            try{
                Path output=Files.createDirectory(folder.resolve("images-"+id));job.state="running";ObjectNode generated=Project.JSON.createObjectNode();
                for(String name:jobTargets){String instruction=prompt+"\n用途："+(name.equals("cover")?"公众号横版封面，主要元素位于中央，横向留白":"正文第"+name.substring(4)+"张横版配图，与整套视觉风格一致，表达不同信息")+"。不要添加水印、Logo或无关文字。";
                    byte[] image=png(generate(instruction,ref),name);AiRing.put(output.resolve(name+".png"),image);generated.put(name,Project.data(image));job.images=generated.deepCopy();job.completed++;
                }
                ObjectNode receipt=Project.JSON.createObjectNode().put("provider","sensenova").put("model",model()).put("watermark_requested",false).put("mode",mode).put("target",target).put("prompt",prompt).put("state","completed");AiRing.put(output.resolve("receipt.json"),Project.JSON.writeValueAsBytes(receipt));job.state="completed";
            }catch(Exception error){job.error="日日新任务未完成。已成功的图片保留；未自动重试或替换文章。请检查服务配置、额度或稍后重试。";job.state="failed";}
            finally{BUSY.set(false);}
        });
        return Project.JSON.createObjectNode().put("id",id).put("state","queued");
    }
    static ObjectNode status(String id) throws Exception {Job job=JOBS.get(id);AiRing.require(job!=null,"图片任务不存在或服务已重启");ObjectNode result=Project.JSON.createObjectNode().put("state",job.state).put("completed",job.completed).put("total",job.total).put("error",job.error);if(job.state.equals("completed")||job.state.equals("failed"))result.set("images",job.images);return result;}
}
