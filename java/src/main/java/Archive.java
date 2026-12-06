import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;

/** 稿件归档：保存工程、不可变素材版本及实际发送回执。 */
final class Archive {
    static Map<String,JsonNode> records(Path studio) throws Exception {
        Map<String,JsonNode> latest=new HashMap<>();Path folder=studio.resolve("archives");if(!Files.isDirectory(folder))return latest;
        try(var stream=Files.list(folder)){
            for(Path directory:stream.filter(p->Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)).sorted().toList()){
                Path file=directory.resolve("record.json");if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))continue;
                JsonNode record=Project.JSON.readTree(AiRing.read(file,1024*1024));String id=record.path("library_id").asText();
                if(!id.isBlank())latest.put(id,record);
            }
        }
        return latest;
    }
    static ObjectNode save(Path source,Path studio,String parent,JsonNode input) throws Exception {
        Path folder=AiRing.dir(studio.resolve("archives"),true);Path stage=Files.createTempDirectory(studio,".archive-");
        try{
            Path project=stage.resolve("project.json");AiRing.put(project,Project.JSON.writeValueAsBytes(input));
            Path version=parent.equals("-")?Project.createProject(source,project):Project.importProject(source,parent,project);String hash=version.getFileName().toString();
            Path attempt=studio.resolve("send-"+hash+".json");JsonNode send=Files.isRegularFile(attempt,LinkOption.NOFOLLOW_LINKS)?Project.JSON.readTree(AiRing.read(attempt,1024*1024)):Project.JSON.createObjectNode();
            boolean verified=false;
            if(send.path("state").asText().equals("readback-verified")){
                Path ledger=Path.of(send.path("ledger").asText());JsonNode proof=Project.JSON.readTree(AiRing.read(ledger,1024*1024));
                verified=proof.path("state").asText().equals("readback-verified")&&proof.path("sha256").asText().equals(hash);
                if(verified)AiRing.put(stage.resolve("wechat-ledger.json"),Project.JSON.writeValueAsBytes(proof));
            }
            ObjectNode record=Project.JSON.createObjectNode().put("title",input.path("title").asText()).put("library_id",input.path("_libraryId").asText()).put("sha256",hash).put("parent_sha256",parent).put("archived_at",new Date().getTime()).put("state",verified?"completed":"edited-pending").put("published",false);
            record.set("send_receipt",send);
            String name=new Date().getTime()+"-"+UUID.randomUUID();Path target=folder.resolve(name);record.put("archive_directory",target.toString());
            AiRing.put(stage.resolve("record.json"),Project.JSON.writeValueAsBytes(record));
            Files.copy(version.resolve("archive.zip"),stage.resolve("revision_FULL.zip"));
            Files.move(stage,target);return record;
        }finally{AiRing.cleanup(stage);}
    }
}
