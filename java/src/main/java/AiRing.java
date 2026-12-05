import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

public final class AiRing {
    static final int LIMIT = 32 * 1024 * 1024;
    static final String[] NAMES = {"article_clean.html","cover_2400x1020.png","body_1.png","body_2.png","body_3.png","body_4.png"};
    static final String[] ATTACHMENTS = {"article.md","article_copy_offline.html","cover_editable.html","facts_sources.json"};
    static final String PREVIEW = "<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>AI响铃 · 390px 本地预览</title><style>body{margin:0;background:#eee;font-family:sans-serif}main{width:390px;max-width:100%;margin:auto;background:#fff}img{width:100%;display:block}iframe{width:100%;height:1200px;border:0}p{padding:12px;font-size:13px}</style><main><p>本地预览 · 请检查全文、标题、封面、图序和横向溢出；此页面不是微信读回证据。</p><img src=\"cover_2400x1020.png\" alt=\"封面\"><iframe sandbox=\"\" referrerpolicy=\"no-referrer\" src=\"article_clean.html\" title=\"正文预览\"></iframe></main></html>\n";
    static final String[] GATE = {"viewport=390","title=pass","body=pass","cover=pass","image_order=pass","layout=pass","account=AI响铃","auth=pass","whitelist=pass","duplicate=clear"};
    static void require(boolean ok, String message) throws IOException { if (!ok) throw new IOException(message); }
    static String sha(byte[] b) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)); }
    static byte[] read(InputStream in, int max) throws IOException {
        byte[] data=in.readNBytes(max+1); require(data.length<=max,"size limit exceeded"); return data;
    }
    static byte[] read(Path p,int max) throws IOException {
        require(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS),"missing/non-regular file: "+p.getFileName());
        try(InputStream in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){return read(in,max);}
    }
    static String utf8(byte[] b) throws CharacterCodingException { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString(); }
    static void digest(String s) throws IOException { require(s.matches("[0-9a-f]{64}"),"invalid SHA-256"); }
    static void id(String s) throws IOException { require(s.matches("[a-z][a-z0-9-]{0,40}"),"invalid source ID"); }
    static Path dir(Path p,boolean create) throws IOException {
        if(create) try{Files.createDirectory(p);}catch(FileAlreadyExistsException ignored){}
        require(Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS),"missing/unsafe directory: "+p); return p;
    }
    static Path source(String root,String id,boolean create) throws IOException {
        id(id);return dir(dir(Path.of(root).toRealPath().resolve("01_原包"),create).resolve(id),create);
    }
    static Map<String,byte[]> unpack(Path archive) throws Exception {
        Map<String,byte[]> out=new HashMap<>();int total=0;
        try(ZipFile z=new ZipFile(archive.toFile(),StandardCharsets.UTF_8)){
            require(z.size()>=NAMES.length && z.size()<=NAMES.length+ATTACHMENTS.length,"expected six required assets and supported attachments");
            var entries=z.entries();
            while(entries.hasMoreElements()){
                ZipEntry e=entries.nextElement();String n=e.getName();
                require((Arrays.asList(NAMES).contains(n)||Arrays.asList(ATTACHMENTS).contains(n))&&!e.isDirectory()&&!out.containsKey(n),"unexpected/duplicate ZIP member");
                require(e.getSize()>=0&&e.getSize()<=LIMIT-total,"uncompressed size limit");
                byte[] b;try(InputStream in=z.getInputStream(e)){b=read(in,LIMIT-total);}
                CRC32 crc=new CRC32();crc.update(b);
                require(b.length==e.getSize()&&crc.getValue()==e.getCrc(),"ZIP size/CRC mismatch");
                total+=b.length;out.put(n,b);
            }
        }
        require(out.keySet().containsAll(Arrays.asList(NAMES)),"missing ZIP members");
        for(int i=1;i<NAMES.length;i++) {
            byte[] b=out.get(NAMES[i]);
            require(b.length>=33&&Arrays.equals(Arrays.copyOf(b,8),new byte[]{(byte)137,80,78,71,13,10,26,10}),"invalid PNG signature");
            ByteBuffer v=ByteBuffer.wrap(b);require(v.getInt(8)==13&&v.getInt(12)==0x49484452,"invalid PNG IHDR");
            int w=v.getInt(16),h=v.getInt(20);require(w>0&&h>0,"invalid PNG dimensions");
            if(i==1)require(w==2400&&h==1020,"invalid cover dimensions");
        }
        String html=utf8(out.get(NAMES[0]));
        Matcher tags=Pattern.compile("(?is)<img\\b[^>]*>").matcher(html);
        int i=2;while(tags.find()){
            Matcher src=Pattern.compile("(?is)\\s+src\\s*=\\s*(['\"])(.*?)\\1").matcher(tags.group());
            require(i<NAMES.length&&src.find(),"invalid body image");
            String n=src.group(2);require(n.equals(NAMES[i])||n.equals("./"+NAMES[i]),"incorrect body image order");i++;
            require(!src.find(),"duplicate img src");
        }
        require(i==NAMES.length,"expected four body images");
        return out;
    }
    static String manifest(Map<String,byte[]> content) throws Exception {
        StringBuilder s=new StringBuilder();for(String n:assetNames(content))s.append(sha(content.get(n))).append("  ").append(n).append('\n');return s.toString();
    }
    static List<String> assetNames(Map<String,byte[]> content) {
        List<String> names=new ArrayList<>(Arrays.asList(NAMES));
        for(String n:ATTACHMENTS)if(content.containsKey(n))names.add(n);
        return names;
    }
    static Path verify(Path parent,String hash) throws Exception {
        digest(hash);Path p=dir(parent.resolve(hash),false);Path a=p.resolve("archive.zip");
        require(sha(read(a,LIMIT)).equals(hash),"archive SHA-256 mismatch");
        Map<String,byte[]> out=unpack(a);
        for(String n:assetNames(out))require(Arrays.equals(read(p.resolve(n),LIMIT),out.get(n)),"asset mismatch: "+n);
        require(utf8(read(p.resolve("manifest.sha256"),4096)).equals(manifest(out)),"manifest mismatch");
        require(utf8(read(p.resolve("preview.html"),8192)).equals(PREVIEW),"preview mismatch");
        String lineage=utf8(read(p.resolve("parent.txt"),128));
        if(!lineage.equals("-\n")){require(lineage.endsWith("\n"),"invalid lineage");String previous=lineage.substring(0,lineage.length()-1);digest(previous);require(!previous.equals(hash),"self parent");dir(parent.resolve(previous),false);}
        return p;
    }
    static void put(Path p,byte[] b) throws IOException {Files.write(p,b,StandardOpenOption.CREATE_NEW);}
    static void put(Path p,String s) throws IOException {put(p,s.getBytes(StandardCharsets.UTF_8));}
    static void cleanup(Path p) throws IOException {
        if(p!=null&&Files.exists(p,LinkOption.NOFOLLOW_LINKS))try(var paths=Files.walk(p)){for(Path x:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(x);}
    }
    static Path ingest(Path source,Path input,String hash,String previous) throws Exception {
        digest(hash);require(input.getFileName().toString().endsWith("_FULL.zip"),"expected _FULL.zip");
        require(!hash.equals(previous),"self parent");if(!previous.equals("-"))verify(source,previous);
        Path lock=source.resolve(".lock");Files.createDirectory(lock);Path stage=null;
        try{
            byte[] data=read(input,LIMIT);require(sha(data).equals(hash),"input SHA-256 mismatch");
            Path dest=source.resolve(hash);
            if(Files.exists(dest,LinkOption.NOFOLLOW_LINKS)){
                verify(source,hash);require(utf8(read(dest.resolve("parent.txt"),128)).equals(previous+"\n"),"parent conflict");return dest;
            }
            stage=Files.createTempDirectory(source,".stage-");put(stage.resolve("archive.zip"),data);
            Map<String,byte[]> out=unpack(stage.resolve("archive.zip"));
            for(String n:assetNames(out))put(stage.resolve(n),out.get(n));
            put(stage.resolve("manifest.sha256"),manifest(out));put(stage.resolve("parent.txt"),previous+"\n");put(stage.resolve("preview.html"),PREVIEW);
            Files.move(stage,dest);stage=null;return dest;
        }finally{try{cleanup(stage);}finally{Files.delete(lock);}}
    }
    static void gate(Path p,String hash,Path evidence,Path screenshot) throws Exception {
        Set<String> expected=new HashSet<>(Arrays.asList(GATE));expected.add("sha256="+hash);
        expected.add("screenshot_sha256="+sha(read(screenshot,LIMIT)));
        List<String> actual=utf8(read(evidence,8192)).lines().toList();
        require(actual.size()==expected.size()&&new HashSet<>(actual).equals(expected),"evidence missing, stale or inconsistent");
        System.out.println("EVIDENCE_VALID_ONLY: external assertions checked; no WeChat write/readback");
    }
    static void run(String[] a) throws Exception {
        if(a.length==5&&a[0].equals("studio")){Studio.start(source(a[1],a[2],false),a[3],Integer.parseInt(a[4]));return;}
        require(a.length>=4,"usage: ingest ROOT SOURCE ZIP SHA [PARENT_SHA] | verify/preview ROOT SOURCE SHA | gate ROOT SOURCE SHA EVIDENCE SCREENSHOT");
        switch(a[0]){
            case "wechat-check", "wechat-inventory" -> {require(a.length==4,"wechat-check/wechat-inventory ROOT SOURCE SHA");System.out.println(Wechat.check(source(a[1],a[2],false),a[3],a[0].equals("wechat-inventory")));}
            case "wechat-duplicate-scan" -> {require(a.length==6,"wechat-duplicate-scan ROOT SOURCE SHA INVENTORY PROJECT");System.out.println(Wechat.duplicateScan(source(a[1],a[2],false),a[3],Path.of(a[4]),Path.of(a[5])));}
            case "wechat-intent" -> {require(a.length==5,"wechat-intent ROOT SOURCE SHA PROJECT");System.out.println(Wechat.intent(source(a[1],a[2],false),a[3],Path.of(a[4])));}
            case "wechat-create" -> {require(a.length==7,"wechat-create ROOT SOURCE SHA PROJECT INVENTORY DUPLICATE");System.out.println(Wechat.create(source(a[1],a[2],false),a[3],Path.of(a[4]),Path.of(a[5]),Path.of(a[6])));}
            case "wechat-recover" -> {require(a.length==6,"wechat-recover ROOT SOURCE SHA PROJECT MEDIA_ID");System.out.println(Wechat.recover(source(a[1],a[2],false),a[3],Path.of(a[4]),a[5]));}
            case "download" -> {require(a.length==4,"download ROOT SOURCE REQUEST.json");System.out.println(Download.download(source(a[1],a[2],true),Path.of(a[3])));}
            case "project-export" -> {require(a.length==5,"project-export ROOT SOURCE SHA OUTPUT.json");Project.exportProject(verify(source(a[1],a[2],false),a[3]),Path.of(a[4]));System.out.println(a[4]);}
            case "project-import" -> {require(a.length==5,"project-import ROOT SOURCE PARENT_SHA PROJECT.json");System.out.println(Project.importProject(source(a[1],a[2],false),a[3],Path.of(a[4])));}
            case "ingest" -> {require(a.length==5||a.length==6,"invalid ingest arguments");System.out.println(ingest(source(a[1],a[2],true),Path.of(a[3]),a[4],a.length==6?a[5]:"-"));}
            case "verify","preview" -> {require(a.length==4,"invalid arguments");Path p=verify(source(a[1],a[2],false),a[3]);System.out.println(a[0].equals("preview")?p.resolve("preview.html"):"VERIFIED "+p);}
            case "gate" -> {require(a.length==6,"invalid gate arguments");Path p=verify(source(a[1],a[2],false),a[3]);gate(p,a[3],Path.of(a[4]),Path.of(a[5]));}
            default -> throw new IOException("unknown command");
        }
    }
    public static void main(String[] args){try{run(args);}catch(Exception e){System.err.println("ERROR: "+e.getMessage());System.exit(1);}}
}
