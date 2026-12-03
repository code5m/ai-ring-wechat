import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Date;
import java.util.concurrent.*;

/** 按上游给出的预期哈希下载原包，入库成功后保存脱敏回执。 */
final class Download {
    static Path download(Path source, Path requestFile) throws Exception {
        JsonNode request; URI url; String hash; String parent;
        try {
            request=Project.JSON.readTree(AiRing.read(requestFile,65536));
            AiRing.require(request.isObject()&&request.path("url").isTextual()&&request.path("sha256").isTextual(),"invalid request");
            url=URI.create(request.path("url").asText());hash=request.path("sha256").asText();
            parent=request.has("parent")?request.path("parent").asText():"-";
            AiRing.require("https".equals(url.getScheme())&&url.getHost()!=null&&url.getRawUserInfo()==null&&url.getRawFragment()==null,"invalid URL");
            AiRing.require(!request.has("parent")||request.path("parent").isTextual(),"invalid parent");
            AiRing.digest(hash);if(!parent.equals("-"))AiRing.digest(parent);
        } catch(Exception e) {throw new IOException("invalid download request (HTTPS URL, SHA-256 and optional parent required)");}
        Path lock=source.resolve(".download-lock");Files.createDirectory(lock);Path stage=null;
        try {
            Path receipts=AiRing.dir(source.resolve("downloads"),true);Path receipt=receipts.resolve(hash+".json");
            if(Files.exists(receipt,LinkOption.NOFOLLOW_LINKS)){
                JsonNode saved=Project.JSON.readTree(AiRing.read(receipt,8192));
                AiRing.require(saved.path("schema").asInt()==1&&saved.path("state").asText().equals("downloaded")&&saved.path("sha256").asText().equals(hash)&&saved.path("parent").asText().equals(parent),"download receipt conflict");
                Path version=AiRing.verify(source,hash);
                AiRing.require(AiRing.utf8(AiRing.read(version.resolve("parent.txt"),128)).equals(parent+"\n"),"parent conflict");
                return version;
            }
            if(!parent.equals("-"))AiRing.verify(source,parent);
            stage=Files.createTempDirectory(source,".download-");Path archive=stage.resolve("original_FULL.zip");
            byte[] data=fetch(url);AiRing.put(archive,data);
            AiRing.require(AiRing.sha(data).equals(hash),"download SHA-256 mismatch");
            Path version=AiRing.ingest(source,archive,hash,parent);AiRing.verify(source,hash);
            ObjectNode saved=Project.JSON.createObjectNode();saved.put("schema",1);saved.put("state","downloaded");
            saved.put("sha256",hash);saved.put("parent",parent);saved.put("bytes",data.length);saved.put("http_status",200);
            saved.put("url_sha256",AiRing.sha(url.toString().getBytes(StandardCharsets.UTF_8)));
            saved.put("origin",url.getScheme()+"://"+url.getRawAuthority());saved.put("received_at",new Date().getTime());
            Path pending=stage.resolve("receipt.json");AiRing.put(pending,Project.JSON.writeValueAsBytes(saved));Files.move(pending,receipt);
            return version;
        } finally {try {AiRing.cleanup(stage);} finally {Files.delete(lock);}}
    }
    static HttpsURLConnection connection(URI url) throws Exception {
        HttpsURLConnection connection=(HttpsURLConnection)url.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);connection.setConnectTimeout(10000);connection.setReadTimeout(10000);
        connection.setRequestProperty("Accept-Encoding","identity");
        String ca=System.getenv("AIRING_CA_FILE");
        if(ca!=null&&!ca.isBlank()){
            try(InputStream input=Files.newInputStream(Path.of(ca))){
                KeyStore store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null,null);int i=0;
                for(var cert:CertificateFactory.getInstance("X.509").generateCertificates(input))store.setCertificateEntry("ca-"+(i++),cert);
                AiRing.require(i>0,"empty CA bundle");TrustManagerFactory factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());factory.init(store);
                SSLContext context=SSLContext.getInstance("TLS");context.init(null,factory.getTrustManagers(),null);connection.setSSLSocketFactory(context.getSocketFactory());
            }catch(Exception e){throw new IOException("invalid AIRING_CA_FILE");}
        }
        return connection;
    }
    static byte[] fetch(URI url) throws Exception {
        HttpsURLConnection connection=connection(url);
        ExecutorService worker=Executors.newSingleThreadExecutor(task->{Thread thread=new Thread(task,"archive-download");thread.setDaemon(true);return thread;});
        Future<byte[]> result=worker.submit(()->{
            AiRing.require(connection.getResponseCode()==200,"download requires HTTP 200");
            long length=connection.getContentLengthLong();AiRing.require(length<=AiRing.LIMIT,"download size limit exceeded");
            try(InputStream input=connection.getInputStream()){
                byte[] data=AiRing.read(input,AiRing.LIMIT);AiRing.require(length<0||length==data.length,"truncated download");return data;
            }
        });
        try {return result.get(60,TimeUnit.SECONDS);}catch(Exception e){result.cancel(true);throw new IOException("download transport/status/size check failed");}
        finally {connection.disconnect();worker.shutdownNow();}
    }
}
