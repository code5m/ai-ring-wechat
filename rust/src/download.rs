use super::*;
use reqwest::{blocking::Client, redirect::Policy, Url, Certificate};
use serde_json::{Value,json};
use std::time::Duration;

pub fn download(source:&Path,request_file:&Path)->Result<PathBuf>{
    let parsed=(||->Result<(Url,String,String,String)>{
        let request:Value=serde_json::from_slice(&read(request_file,65536)?)?;
        let raw=request["url"].as_str().ok_or("missing URL")?;
        require(!raw.chars().any(|c|c.is_control()||c.is_whitespace())&&!raw.contains('\\'),"invalid URL")?;
        let url=Url::parse(raw)?;
        require(raw.starts_with("https://")&&url.host_str().is_some()&&url.username().is_empty()&&url.password().is_none()&&url.fragment().is_none(),"invalid URL")?;
        let hash=request["sha256"].as_str().ok_or("missing hash")?.to_owned();digest(&hash)?;
        let parent=match request.get("parent"){None=>"-",Some(v)=>v.as_str().ok_or("invalid parent")?}.to_owned();
        if parent!="-"{digest(&parent)?;}Ok((url,hash,parent,sha(raw.as_bytes())))
    })().map_err(|_|"invalid download request (HTTPS URL, SHA-256 and optional parent required)")?;
    let (url,hash,parent,url_hash)=parsed;
    let lock=source.join(".download-lock");fs::create_dir(&lock)?;let _lock=Cleanup(lock);
    let receipts=dir(source.join("downloads"),true)?;let receipt=receipts.join(format!("{}.json",hash));
    if fs::symlink_metadata(&receipt).is_ok(){
        let saved:Value=serde_json::from_slice(&read(&receipt,8192)?)?;
        require(saved["schema"]==1&&saved["state"]=="downloaded"&&saved["sha256"]==hash&&saved["parent"]==parent,"download receipt conflict")?;
        let version=verify(source,&hash)?;require(read(&version.join("parent.txt"),128)?==format!("{}\n",parent).as_bytes(),"parent conflict")?;return Ok(version);
    }
    if parent!="-"{verify(source,&parent)?;}
    let stage=source.join(format!(".download-{}-{}",std::process::id(),SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos()));
    fs::create_dir(&stage)?;let _stage=Cleanup(stage.clone());
    let mut builder=Client::builder().https_only(true).redirect(Policy::none()).timeout(Duration::from_secs(60)).connect_timeout(Duration::from_secs(10));
    if let Ok(ca)=env::var("AIRING_CA_FILE"){
        let certificates=Certificate::from_pem_bundle(&read(Path::new(&ca),1024*1024)?).map_err(|_|"invalid AIRING_CA_FILE")?;
        require(!certificates.is_empty(),"empty CA bundle")?;
        for certificate in certificates{builder=builder.add_root_certificate(certificate);}
    }
    let data=(||->Result<Vec<u8>>{
        let response=builder.build()?.get(url.clone()).header("Accept-Encoding","identity").send()?;
        require(response.status().as_u16()==200,"download requires HTTP 200")?;
        let length=response.content_length();require(length.map(|n|n<=LIMIT as u64).unwrap_or(true),"download size limit")?;
        let data=bounded(response,LIMIT)?;require(length.map(|n|n==data.len() as u64).unwrap_or(true),"truncated download")?;Ok(data)
    })().map_err(|_|"download transport/status/size check failed")?;
    require(sha(&data)==hash,"download SHA-256 mismatch")?;
    let archive=stage.join("original_FULL.zip");put(&archive,&data)?;
    let version=ingest(source,&archive,&hash,&parent)?;verify(source,&hash)?;
    let saved=json!({"schema":1,"state":"downloaded","sha256":hash,"parent":parent,"bytes":data.len(),"http_status":200,
        "url_sha256":url_hash,"origin":url.origin().ascii_serialization(),
        "received_at":SystemTime::now().duration_since(UNIX_EPOCH)?.as_millis()});
    let pending=stage.join("receipt.json");put(&pending,&serde_json::to_vec(&saved)?)?;fs::rename(pending,receipt)?;Ok(version)
}
