use std::{collections::{BTreeMap, BTreeSet}, env, error::Error, fs::{self,File}, io::{self,Read,Write}, path::{Path,PathBuf}, time::{SystemTime,UNIX_EPOCH}};
use sha2::{Digest,Sha256};
use regex::Regex;
use zip::ZipArchive;
mod project;
mod download;
mod wechat;

type Result<T> = std::result::Result<T,Box<dyn Error>>;
const LIMIT:usize=32*1024*1024;
const NAMES:[&str;6]=["article_clean.html","cover_2400x1020.png","body_1.png","body_2.png","body_3.png","body_4.png"];
const ATTACHMENTS:[&str;4]=["article.md","article_copy_offline.html","cover_editable.html","facts_sources.json"];
const PREVIEW:&str="<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>AI响铃 · 390px 本地预览</title><style>body{margin:0;background:#eee;font-family:sans-serif}main{width:390px;max-width:100%;margin:auto;background:#fff}img{width:100%;display:block}iframe{width:100%;height:1200px;border:0}p{padding:12px;font-size:13px}</style><main><p>本地预览 · 请检查全文、标题、封面、图序和横向溢出；此页面不是微信读回证据。</p><img src=\"cover_2400x1020.png\" alt=\"封面\"><iframe sandbox=\"\" referrerpolicy=\"no-referrer\" src=\"article_clean.html\" title=\"正文预览\"></iframe></main></html>\n";
const GATE:[&str;10]=["viewport=390","title=pass","body=pass","cover=pass","image_order=pass","layout=pass","account=AI响铃","auth=pass","whitelist=pass","duplicate=clear"];
fn require(ok:bool,message:&str)->Result<()> {if ok {Ok(())}else{Err(io::Error::new(io::ErrorKind::InvalidData,message).into())}}
fn sha(b:&[u8])->String{format!("{:x}",Sha256::digest(b))}
fn digest(h:&str)->Result<()>{require(h.len()==64&&h.bytes().all(|c|c.is_ascii_digit()||(b'a'..=b'f').contains(&c)),"invalid SHA-256")}
fn bounded(r:impl Read,max:usize)->Result<Vec<u8>>{let mut b=Vec::new();r.take((max+1) as u64).read_to_end(&mut b)?;require(b.len()<=max,"size limit exceeded")?;Ok(b)}
fn read(p:&Path,max:usize)->Result<Vec<u8>>{require(fs::symlink_metadata(p)?.file_type().is_file(),"missing/non-regular file")?;bounded(File::open(p)?,max)}
fn dir(p:PathBuf,create:bool)->Result<PathBuf>{
    if create {match fs::create_dir(&p){Ok(())=>{},Err(e) if e.kind()==io::ErrorKind::AlreadyExists=>{},Err(e)=>return Err(e.into())}}
    require(fs::symlink_metadata(&p)?.file_type().is_dir(),"missing/unsafe directory")?;Ok(p)
}
fn source(root:&str,id:&str,create:bool)->Result<PathBuf>{
    require(Regex::new("^[a-z][a-z0-9-]{0,40}$")?.is_match(id),"invalid source ID")?;
    dir(dir(fs::canonicalize(root)?.join("01_原包"),create)?.join(id),create)
}
fn unpack(archive:&Path)->Result<BTreeMap<String,Vec<u8>>>{
    let mut zip=ZipArchive::new(File::open(archive)?)?;
    require(zip.len()>=NAMES.len()&&zip.len()<=NAMES.len()+ATTACHMENTS.len(),"expected six required assets and supported attachments")?;
    let mut out=BTreeMap::new();let mut total=0usize;
    for i in 0..zip.len(){
        let mut f=zip.by_index(i)?;let n=f.name().to_owned();
        require((NAMES.contains(&n.as_str())||ATTACHMENTS.contains(&n.as_str()))&&!f.is_dir()&&!out.contains_key(&n),"unexpected/duplicate ZIP member")?;
        if let Some(mode)=f.unix_mode(){require(mode&0o170000==0||mode&0o170000==0o100000,"non-regular ZIP member")?;}
        let size=f.size();require(size<=(LIMIT-total) as u64,"uncompressed size limit")?;
        let b=bounded(&mut f,LIMIT-total)?;require(b.len() as u64==size,"ZIP size mismatch")?;
        total+=b.len();out.insert(n,b);
    }
    require(NAMES.iter().all(|n|out.contains_key(*n)),"missing ZIP members")?;
    for (i,n) in NAMES.iter().enumerate().skip(1){
        let b=&out[*n];require(b.len()>=33&&b[..8]==[137,80,78,71,13,10,26,10],"invalid PNG signature")?;
        require(b[8..16]==[0,0,0,13,73,72,68,82],"invalid PNG IHDR")?;
        let w=u32::from_be_bytes(b[16..20].try_into()?);let h=u32::from_be_bytes(b[20..24].try_into()?);
        require(w>0&&w<=i32::MAX as u32&&h>0&&h<=i32::MAX as u32,"invalid PNG dimensions")?;
        if i==1{require(w==2400&&h==1020,"invalid cover dimensions")?;}
    }
    let html=std::str::from_utf8(&out[NAMES[0]])?;
    let tags=Regex::new(r"(?is)<img\b[^>]*>")?;
    let src=Regex::new(r#"(?is)\s+src\s*=\s*(?:"([^"]*)"|'([^']*)')"#)?;
    let mut i=2;for tag in tags.find_iter(html){
        let mut matches=src.captures_iter(tag.as_str());
        let c=matches.next().ok_or("missing body image src")?;
        let n=c.get(1).or_else(||c.get(2)).ok_or("missing src")?.as_str();
        require(i<NAMES.len()&&(n==NAMES[i]||n==format!("./{}",NAMES[i])),"incorrect body image order")?;
        require(matches.next().is_none(),"duplicate img src")?;i+=1;
    }
    require(i==NAMES.len(),"expected four body images")?;Ok(out)
}
fn asset_names(m:&BTreeMap<String,Vec<u8>>)->Vec<&'static str>{NAMES.into_iter().chain(ATTACHMENTS.into_iter().filter(|n|m.contains_key(*n))).collect()}
fn manifest(m:&BTreeMap<String,Vec<u8>>)->String{asset_names(m).iter().map(|n|format!("{}  {}\n",sha(&m[*n]),n)).collect()}
fn verify(parent:&Path,hash:&str)->Result<PathBuf>{
    digest(hash)?;let p=dir(parent.join(hash),false)?;let a=p.join("archive.zip");
    require(sha(&read(&a,LIMIT)?)==hash,"archive SHA-256 mismatch")?;
    let m=unpack(&a)?;
    for n in asset_names(&m){require(read(&p.join(n),LIMIT)?==m[n],"asset mismatch")?;}
    require(read(&p.join("manifest.sha256"),4096)?==manifest(&m).as_bytes(),"manifest mismatch")?;
    require(read(&p.join("preview.html"),8192)?==PREVIEW.as_bytes(),"preview mismatch")?;
    let lineage=String::from_utf8(read(&p.join("parent.txt"),128)?)?;
    if lineage!="-\n"{let old=lineage.strip_suffix('\n').ok_or("invalid lineage")?;digest(old)?;require(old!=hash,"self parent")?;dir(parent.join(old),false)?;}
    Ok(p)
}
fn put(p:&Path,b:&[u8])->Result<()>{fs::OpenOptions::new().write(true).create_new(true).open(p)?.write_all(b)?;Ok(())}
struct Cleanup(PathBuf);impl Drop for Cleanup{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
fn ingest(parent:&Path,input:&Path,hash:&str,previous:&str)->Result<PathBuf>{
    digest(hash)?;require(input.file_name().and_then(|x|x.to_str()).map(|x|x.ends_with("_FULL.zip")).unwrap_or(false),"expected _FULL.zip")?;
    require(hash!=previous,"self parent")?;if previous!="-"{verify(parent,previous)?;}
    let lock=parent.join(".lock");fs::create_dir(&lock)?;let _lock=Cleanup(lock);
    let data=read(input,LIMIT)?;require(sha(&data)==hash,"input SHA-256 mismatch")?;
    let dest=parent.join(hash);
    match fs::symlink_metadata(&dest){
        Ok(_)=>{verify(parent,hash)?;require(read(&dest.join("parent.txt"),128)?==format!("{}\n",previous).as_bytes(),"parent conflict")?;return Ok(dest);},
        Err(e) if e.kind()==io::ErrorKind::NotFound=>{},Err(e)=>return Err(e.into())
    }
    let stage=parent.join(format!(".stage-{}-{}",std::process::id(),SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos()));
    fs::create_dir(&stage)?;let _stage=Cleanup(stage.clone());
    put(&stage.join("archive.zip"),&data)?;let m=unpack(&stage.join("archive.zip"))?;
    for n in asset_names(&m){put(&stage.join(n),&m[n])?;}
    put(&stage.join("manifest.sha256"),manifest(&m).as_bytes())?;
    put(&stage.join("parent.txt"),format!("{}\n",previous).as_bytes())?;
    put(&stage.join("preview.html"),PREVIEW.as_bytes())?;fs::rename(&stage,&dest)?;Ok(dest)
}
fn gate(hash:&str,evidence:&Path,screenshot:&Path)->Result<()>{
    let mut expected:BTreeSet<String>=GATE.iter().map(|s|s.to_string()).collect();
    expected.insert(format!("sha256={}",hash));expected.insert(format!("screenshot_sha256={}",sha(&read(screenshot,LIMIT)?)));
    let text=String::from_utf8(read(evidence,8192)?)?;let actual:BTreeSet<String>=text.lines().map(str::to_owned).collect();
    require(actual==expected&&text.lines().count()==expected.len(),"evidence missing, stale or inconsistent")?;
    println!("EVIDENCE_VALID_ONLY: external assertions checked; no WeChat write/readback");Ok(())
}
fn run(a:Vec<String>)->Result<()>{
    require(a.len()>=4,"usage: ingest ROOT SOURCE ZIP SHA [PARENT_SHA] | verify/preview ROOT SOURCE SHA | gate ROOT SOURCE SHA EVIDENCE SCREENSHOT")?;
    match a[0].as_str(){
        "wechat-check"|"wechat-inventory"=>{require(a.len()==4,"wechat-check/wechat-inventory ROOT SOURCE SHA")?;let p=wechat::check(&source(&a[1],&a[2],false)?,&a[3],a[0]=="wechat-inventory")?;println!("{}",p.display());},
        "wechat-duplicate-scan"=>{require(a.len()==6,"wechat-duplicate-scan ROOT SOURCE SHA INVENTORY PROJECT")?;let p=wechat::duplicate_scan(&source(&a[1],&a[2],false)?,&a[3],Path::new(&a[4]),Path::new(&a[5]))?;println!("{}",p.display());},
        "wechat-intent"=>{require(a.len()==5,"wechat-intent ROOT SOURCE SHA PROJECT")?;let p=wechat::intent(&source(&a[1],&a[2],false)?,&a[3],Path::new(&a[4]))?;println!("{}",p.display());},
        "wechat-create"=>{require(a.len()==7,"wechat-create ROOT SOURCE SHA PROJECT INVENTORY DUPLICATE")?;let p=wechat::create(&source(&a[1],&a[2],false)?,&a[3],Path::new(&a[4]),Path::new(&a[5]),Path::new(&a[6]))?;println!("{}",p.display());},
        "wechat-recover"=>{require(a.len()==6,"wechat-recover ROOT SOURCE SHA PROJECT MEDIA_ID")?;let p=wechat::recover(&source(&a[1],&a[2],false)?,&a[3],Path::new(&a[4]),&a[5])?;println!("{}",p.display());},
        "download"=>{require(a.len()==4,"download ROOT SOURCE REQUEST.json")?;let p=download::download(&source(&a[1],&a[2],true)?,Path::new(&a[3]))?;println!("{}",p.display());},
        "project-export"=>{require(a.len()==5,"project-export ROOT SOURCE SHA OUTPUT.json")?;let p=verify(&source(&a[1],&a[2],false)?,&a[3])?;project::export(&p,Path::new(&a[4]))?;println!("{}",a[4]);},
        "project-import"=>{require(a.len()==5,"project-import ROOT SOURCE PARENT_SHA PROJECT.json")?;let p=project::import(&source(&a[1],&a[2],false)?,&a[3],Path::new(&a[4]))?;println!("{}",p.display());},
        "ingest"=>{require(a.len()==5||a.len()==6,"invalid ingest arguments")?;let p=ingest(&source(&a[1],&a[2],true)?,Path::new(&a[3]),&a[4],a.get(5).map(String::as_str).unwrap_or("-"))?;println!("{}",p.display());},
        "verify"|"preview"=>{require(a.len()==4,"invalid arguments")?;let p=verify(&source(&a[1],&a[2],false)?,&a[3])?;if a[0]=="preview"{println!("{}",p.join("preview.html").display())}else{println!("VERIFIED {}",p.display())}},
        "gate"=>{require(a.len()==6,"invalid gate arguments")?;verify(&source(&a[1],&a[2],false)?,&a[3])?;gate(&a[3],Path::new(&a[4]),Path::new(&a[5]))?;},
        _=>return Err("unknown command".into())
    }Ok(())
}
fn main(){if let Err(e)=run(env::args().skip(1).collect()){eprintln!("ERROR: {}",e);std::process::exit(1)}}
