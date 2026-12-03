use super::*;
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use zip::{ZipWriter, write::SimpleFileOptions};

fn image(value:&str)->Result<Vec<u8>>{
    let data=STANDARD.decode(value.strip_prefix("data:image/png;base64,").ok_or("project images must be embedded PNG")?)?;
    require(data.len()<=LIMIT,"image size limit")?;Ok(data)
}
fn section(html:&str,tag:&str)->Result<String>{
    let re=Regex::new(&format!(r"(?is)<{}\b[^>]*>(.*?)</{}>",tag,tag))?;
    Ok(re.captures(html).map(|c|c[1].to_owned()).unwrap_or_else(||html.to_owned()))
}
fn metadata(html:&str)->Result<Value>{
    let tags=Regex::new(r"(?is)<meta\b[^>]*>")?;
    let name=Regex::new(r#"(?i)\bname\s*=\s*["']ai-ring-project["']"#)?;
    let content=Regex::new(r#"(?i)\bcontent\s*=\s*["']([^"']*)["']"#)?;
    for t in tags.find_iter(html){if name.is_match(t.as_str()){
        let c=content.captures(t.as_str()).ok_or("invalid project metadata")?;
        let v:Value=serde_json::from_slice(&STANDARD.decode(&c[1])?)?;
        require(v.is_object(),"invalid project metadata")?;return Ok(v);
    }}Ok(json!({}))
}
pub fn export(version:&Path,output:&Path)->Result<()>{
    let html=String::from_utf8(read(&version.join("article_clean.html"),LIMIT)?)?;
    let mut body=section(&section(&html,"body")?,"article")?;
    let src=Regex::new(r#"(?is)(<img\b[^>]*?\s+src\s*=\s*)(["'])(.*?)(["'])"#)?;
    let mut i=0usize;let mut assets=Vec::new();
    for n in &NAMES[2..]{assets.push(format!("data:image/png;base64,{}",STANDARD.encode(read(&version.join(n),LIMIT)?)));}
    require(src.captures_iter(&body).count()==4,"expected four body images")?;
    body=src.replace_all(&body,|c:&regex::Captures|{let s=format!("{}\"{}\"",&c[1],assets[i]);i+=1;s}).into_owned();
    let title_re=Regex::new(r"(?is)<title\b[^>]*>(.*?)</title>")?;
    let h1=Regex::new(r"(?is)<h1\b[^>]*>(.*?)</h1>")?;
    let title=title_re.captures(&html).or_else(||h1.captures(&html)).map(|c|html_escape::decode_html_entities(&c[1]).to_string()).unwrap_or_default();
    let mut p=metadata(&html)?;
    p["version"]=json!(2);p["title"]=json!(title);p["body"]=json!(body);
    p["cover"]=json!(format!("data:image/png;base64,{}",STANDARD.encode(read(&version.join(NAMES[1]),LIMIT)?)));
    let m=p.as_object_mut().ok_or("invalid project")?;
    m.entry("account").or_insert(json!("AI响铃"));m.entry("author").or_insert(json!("AI响铃"));m.entry("showCover").or_insert(json!(false));
    put(output,&serde_json::to_vec(&p)?)
}
pub fn import(source:&Path,parent:&str,input:&Path)->Result<PathBuf>{
    verify(source,parent)?;
    let mut p:Value=serde_json::from_slice(&read(input,64*1024*1024)?)?;
    require(p.is_object()&&p["version"]==2,"expected V2 project")?;
    let title=p["title"].as_str().ok_or("project title required")?.to_owned();
    require(!title.trim().is_empty(),"project title required")?;
    let mut body=p["body"].as_str().ok_or("project body required")?.to_owned();
    let active=Regex::new(r"(?is)<\s*(script|iframe|object|embed|form|link|base|style)\b|\s(on[a-z]+|srcset)\s*=")?;
    require(!active.is_match(&body),"active/embedded project content not supported")?;
    let tags=Regex::new(r"(?is)<img\b[^>]*>")?;
    let src=Regex::new(r#"(?is)\s+src\s*=\s*(?:"([^"]*)"|'([^']*)')"#)?;
    let mut assets=BTreeMap::new();assets.insert(NAMES[1].to_string(),image(p["cover"].as_str().ok_or("project cover required")?)?);
    let mut edits=Vec::new();let mut i=2;
    for t in tags.find_iter(&body){
        require(i<NAMES.len(),"too many project images")?;
        let matches:Vec<_>=src.captures_iter(t.as_str()).collect();require(matches.len()==1,"expected one image src")?;
        let c=&matches[0];let v=c.get(1).or_else(||c.get(2)).ok_or("image src required")?;
        assets.insert(NAMES[i].to_string(),image(v.as_str())?);
        edits.push((t.start()+v.start(),t.start()+v.end(),NAMES[i]));i+=1;
    }
    require(i==6,"expected four project images")?;
    for (start,end,name) in edits.into_iter().rev(){body.replace_range(start..end,name);}
    let m=p.as_object_mut().ok_or("invalid project")?;m.remove("body");m.remove("cover");m.remove("mediaId");
    let html=format!("<!doctype html><html><head><meta charset=\"utf-8\"><title>{}</title><meta name=\"ai-ring-project\" content=\"{}\"></head><body><article>{}</article></body></html>",html_escape::encode_text(&title),STANDARD.encode(serde_json::to_vec(&p)?),body);
    assets.insert(NAMES[0].to_string(),html.into_bytes());
    let stage=source.join(format!(".project-{}-{}",std::process::id(),SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos()));
    fs::create_dir(&stage)?;let _cleanup=Cleanup(stage.clone());let archive=stage.join("revision_FULL.zip");
    let mut z=ZipWriter::new(File::create(&archive)?);
    for name in NAMES{z.start_file(name,SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated))?;z.write_all(&assets[name])?;}
    z.finish()?;
    let hash=sha(&read(&archive,LIMIT)?);ingest(source,&archive,&hash,parent)
}
