use super::*;
use reqwest::{blocking::Client,redirect::Policy};
use serde_json::{Value,json};
use std::time::Duration;
use std::io::Cursor;
use image::{ImageReader, codecs::jpeg::JpegEncoder};

const BASE:&str="https://api.weixin.qq.com/cgi-bin/";
fn request(client:&Client,route:&str,payload:Option<Value>,token:&str)->Result<Value>{
    let bytes=(||->Result<Vec<u8>>{
        let url=format!("{}{}",BASE,route);
        let mut request=if let Some(data)=payload{client.post(url).header("Content-Type","application/json").body(serde_json::to_vec(&data)?)}else{client.get(url)};
        if !token.is_empty(){request=request.query(&[("access_token",token)]);}
        let response=request.send()?;require(response.status().as_u16()==200,"WECHAT_HTTP_FAILED")?;bounded(response,2*1024*1024)
    })().map_err(|_|"WECHAT_TRANSPORT_FAILED")?;
    let response:Value=serde_json::from_slice(&bytes).map_err(|_|"WECHAT_RESPONSE_INVALID")?;
    require(response.is_object(),"WECHAT_RESPONSE_INVALID")?;
    if let Some(code)=response.get("errcode"){
        let code=code.as_i64().ok_or("WECHAT_RESPONSE_INVALID")?;
        require(code==0,&format!("WECHAT_API_{}",code))?;
    }Ok(response)
}
fn upload(client:&Client,route:&str,token:&str,name:&str,bytes:Vec<u8>,mime:&str)->Result<Value>{
    let part=reqwest::blocking::multipart::Part::bytes(bytes).file_name(name.to_owned()).mime_str(mime)?;let form=reqwest::blocking::multipart::Form::new().part("media",part);let response=client.post(format!("{}{}",BASE,route)).query(&[("access_token",token)]).multipart(form).send()?;let data=bounded(response,2*1024*1024)?;let v:Value=serde_json::from_slice(&data)?;require(v.get("errcode").and_then(Value::as_i64).unwrap_or(0)==0,"WECHAT_UPLOAD_FAILED")?;Ok(v)
}
fn cover_jpeg(bytes:Vec<u8>)->Result<Vec<u8>>{
    let image=ImageReader::new(Cursor::new(bytes)).with_guessed_format()?.decode()?.resize_exact(300,128,image::imageops::FilterType::Triangle);for quality in (20..=90).rev().step_by(10){let mut out=Vec::new();JpegEncoder::new_with_quality(&mut out,quality).encode_image(&image)?;if out.len()<=64*1024{return Ok(out)}}Err("WECHAT_COVER_TOO_LARGE".into())
}
pub fn check(source:&Path,hash:&str,inventory:bool)->Result<PathBuf>{
    verify(source,hash)?;
    let app_id=env::var("WECHAT_APP_ID").map_err(|_|"WECHAT_ACCOUNT_NOT_CONFIGURED")?;
    let secret=env::var("WECHAT_APP_SECRET").map_err(|_|"WECHAT_ACCOUNT_NOT_CONFIGURED")?;
    require(Regex::new("^wx[0-9a-fA-F]{16}$")?.is_match(&app_id)&&!secret.trim().is_empty(),"WECHAT_ACCOUNT_NOT_CONFIGURED")?;
    let client=Client::builder().https_only(true).redirect(Policy::none()).timeout(Duration::from_secs(30)).connect_timeout(Duration::from_secs(10)).build().map_err(|_|"WECHAT_HTTP_CONFIG_FAILED")?;
    let auth=request(&client,"stable_token",Some(json!({"grant_type":"client_credential","appid":app_id,"secret":secret,"force_refresh":false})),"")?;
    let token=auth["access_token"].as_str().ok_or("WECHAT_TOKEN_INVALID")?;require(!token.trim().is_empty()&&token.len()<4096,"WECHAT_TOKEN_INVALID")?;
    let count=request(&client,"draft/count",None,token)?;
    let count=count["total_count"].as_u64().ok_or("WECHAT_COUNT_INVALID")?;
    let profile=request(&client,"account/getaccountbasicinfo",None,token)?;
    let name=profile.get("nickname").or_else(||profile.get("nick_name")).and_then(Value::as_str).ok_or("WECHAT_ACCOUNT_UNCONFIRMED")?;
    require(name.trim()=="AI响铃"||name.trim()=="AI 响铃","WECHAT_ACCOUNT_MISMATCH_OR_UNCONFIRMED")?;
    let now=SystemTime::now().duration_since(UNIX_EPOCH)?;
    let mut receipt=json!({"schema":1,"mode":"live","state":"wechat-read-verified","sha256":hash,"account":"AI响铃","account_sha256":sha(app_id.as_bytes()),"draft_count":count,"checked_at":now.as_millis(),"write_performed":false});
    if inventory{
        require(count<=2000,"WECHAT_SCAN_LIMIT")?;
        let mut items=Vec::new();let mut seen=std::collections::HashSet::new();
        while (items.len() as u64)<count{
            let page=request(&client,"draft/batchget",Some(json!({"offset":items.len(),"count":20,"no_content":0})),token)?;
            let batch=page["item"].as_array().ok_or("WECHAT_SCAN_INCOMPLETE_OR_CHANGED")?;
            require(page["total_count"].as_u64()==Some(count)&&!batch.is_empty()&&batch.len()<=20&&page["item_count"].as_u64()==Some(batch.len() as u64)&&(items.len()+batch.len()) as u64<=count,"WECHAT_SCAN_INCOMPLETE_OR_CHANGED")?;
            for item in batch{
                let id=item["media_id"].as_str().ok_or("WECHAT_SCAN_ITEM_INVALID")?;
                let articles=item["content"]["news_item"].as_array().ok_or("WECHAT_SCAN_ITEM_INVALID")?;
                require(!id.trim().is_empty()&&seen.insert(id.to_string())&&!articles.is_empty(),"WECHAT_SCAN_ITEM_INVALID")?;
                for article in articles{require(article["title"].is_string()&&article["content"].is_string(),"WECHAT_SCAN_ARTICLE_INVALID")?;}
                items.push(item.clone());
            }
        }
        let after=request(&client,"draft/count",None,token)?;
        require(after["total_count"].as_u64()==Some(count),"WECHAT_SCAN_INCOMPLETE_OR_CHANGED")?;
        receipt["state"]=json!("wechat-inventory-read");receipt["duplicate_verdict"]=json!("not_evaluated");receipt["drafts"]=json!(items);
    }
    let folder=dir(dir(source.join("wechat-checks"),true)?.join(hash),true)?;
    let output=folder.join(format!("check-{}-{}.json",now.as_millis(),now.as_nanos()));put(&output,&serde_json::to_vec(&receipt)?)?;Ok(output)
}
pub fn duplicate_scan(source:&Path,hash:&str,inventory:&Path,project:&Path)->Result<PathBuf>{
    verify(source,hash)?; let inv:Value=serde_json::from_slice(&read(inventory,32*1024*1024)?)?; let p:Value=serde_json::from_slice(&read(project,64*1024*1024)?)?;
    require(inv["sha256"]==hash&&inv["state"]=="wechat-inventory-read","WECHAT_INVENTORY_INVALID")?;
    let title=p["title"].as_str().unwrap_or("").trim();let url=p["sourceUrl"].as_str().unwrap_or("").trim();let mut matches=Vec::new();
    for item in inv["drafts"].as_array().ok_or("WECHAT_INVENTORY_INVALID")? {for article in item["content"]["news_item"].as_array().ok_or("WECHAT_INVENTORY_INVALID")? {
        let t=article["title"].as_str().unwrap_or("").trim();let u=article["content_source_url"].as_str().unwrap_or("").trim();let reason=if !title.is_empty()&&title==t {if !url.is_empty()&&url==u{"title_and_source_url"}else{"title"}} else if !url.is_empty()&&url==u{"source_url"}else{""};
        if !reason.is_empty(){matches.push(json!({"media_id":item["media_id"],"title":t,"reason":reason}));}
    }}
    let now=SystemTime::now().duration_since(UNIX_EPOCH)?;let out=json!({"schema":1,"state":if matches.is_empty(){"no-exact-match"}else{"duplicate-candidates"},"sha256":hash,"scanned_inventory":inventory,"matches":matches,"write_performed":false});let folder=dir(dir(source.join("wechat-checks"),true)?.join(hash),true)?;let output=folder.join(format!("duplicate-{}-{}.json",now.as_millis(),now.as_nanos()));put(&output,&serde_json::to_vec(&out)?)?;Ok(output)
}
pub fn intent(source:&Path,hash:&str,project:&Path)->Result<PathBuf>{
    verify(source,hash)?;let p:Value=serde_json::from_slice(&read(project,64*1024*1024)?)?;let title=p["title"].as_str().ok_or("WECHAT_DRAFT_INPUT_INVALID")?;require(!title.trim().is_empty(),"WECHAT_DRAFT_INPUT_INVALID")?;let now=SystemTime::now().duration_since(UNIX_EPOCH)?;let out=json!({"schema":1,"state":"pending","sha256":hash,"title":title,"created_at":now.as_millis(),"write_performed":false,"outcome_unknown":false});let folder=dir(source.join("wechat-ledger"),true)?;let f=folder.join(format!("intent-{}-{}.json",now.as_millis(),now.as_nanos()));put(&f,&serde_json::to_vec(&out)?)?;Ok(f)
}
pub fn create(source:&Path,hash:&str,project:&Path,inventory:&Path,duplicate:&Path)->Result<PathBuf>{
    let version=verify(source,hash)?;
    let inv:Value=serde_json::from_slice(&read(inventory,32*1024*1024)?)?;
    let dup:Value=serde_json::from_slice(&read(duplicate,1024*1024)?)?;
    let project:Value=serde_json::from_slice(&read(project,64*1024*1024)?)?;
    let now=SystemTime::now().duration_since(UNIX_EPOCH)?;
    require(inv["sha256"]==hash&&inv["state"]=="wechat-inventory-read"&&(now.as_millis() as i64)-inv["checked_at"].as_i64().unwrap_or(0)<=300000&&dup["sha256"]==hash&&dup["state"]=="no-exact-match","WECHAT_WRITE_PREREQUISITES_FAILED")?;
    let title=project["title"].as_str().ok_or("WECHAT_DRAFT_INPUT_INVALID")?;
    require(!title.trim().is_empty(),"WECHAT_DRAFT_INPUT_INVALID")?;
    let app=env::var("WECHAT_APP_ID").map_err(|_|"WECHAT_ACCOUNT_NOT_CONFIGURED")?;
    let secret=env::var("WECHAT_APP_SECRET").map_err(|_|"WECHAT_ACCOUNT_NOT_CONFIGURED")?;
    let client=Client::builder().https_only(true).redirect(Policy::none()).timeout(Duration::from_secs(60)).build()?;
    let auth=request(&client,"stable_token",Some(json!({"grant_type":"client_credential","appid":app,"secret":secret})),"")?;
    let token=auth["access_token"].as_str().ok_or("WECHAT_TOKEN_INVALID")?;
    require(!token.trim().is_empty()&&token.len()<4096,"WECHAT_TOKEN_INVALID")?;
    let folder=dir(source.join("wechat-ledger"),true)?;
    let ledger=folder.join(format!("write-{}-{}.json",now.as_millis(),now.as_nanos()));
    let mut state=json!({"schema":1,"state":"writing","sha256":hash,"title":title,"created_at":now.as_millis(),"write_performed":false,"outcome_unknown":false});
    put(&ledger,&serde_json::to_vec(&state)?)?;
    let cover_id=upload(&client,"material/add_material",token,"cover.jpg",cover_jpeg(read(&version.join("cover_2400x1020.png"),LIMIT)?)?,"image/jpeg")?["media_id"].as_str().ok_or("WECHAT_COVER_MEDIA_ID_MISSING")?.to_owned();
    let mut html=String::from_utf8(read(&version.join("article_clean.html"),LIMIT)?)?;
    for i in 1..=4{
        let url=upload(&client,"media/uploadimg",token,&format!("body_{}.png",i),read(&version.join(format!("body_{}.png",i)),LIMIT)?,"image/png")?["url"].as_str().ok_or("WECHAT_BODY_IMAGE_URL_MISSING")?.to_owned();
        html=html.replace(&format!("body_{}.png",i),&url);
    }
    let payload=json!({"articles":[{"article_type":"news","title":title,"author":project["author"].as_str().unwrap_or("AI响铃"),"digest":project["summary"].as_str().unwrap_or(""),"content":html,"thumb_media_id":cover_id,"need_open_comment":0,"only_fans_can_comment":0}]});
    let added=match request(&client,"draft/add",Some(payload),token){
        Ok(value)=>value,
        Err(error)=>{
            state["state"]=json!("outcome-unknown");state["outcome_unknown"]=json!(true);
            fs::write(&ledger,serde_json::to_vec(&state)?)?;
            return Err(error)
        }
    };
    let media=added["media_id"].as_str().ok_or("WECHAT_DRAFT_MEDIA_ID_MISSING")?;
    state["state"]=json!("created-readback-pending");state["media_id"]=json!(media);state["write_performed"]=json!(true);
    fs::write(&ledger,serde_json::to_vec(&state)?)?;
    let readback=request(&client,"draft/get",Some(json!({"media_id":media})),token)?;
    let article=&readback["news_item"][0];
    let content=article["content"].as_str().ok_or("WECHAT_DRAFT_READBACK_MISMATCH")?;
    require(article["title"].as_str()==Some(title)&&!content.trim().is_empty()&&Regex::new(r"(?is)<img\b")?.find_iter(content).count()==4&&article["thumb_url"].as_str().map(|url|url.starts_with("http://")||url.starts_with("https://")).unwrap_or(false),"WECHAT_DRAFT_READBACK_MISMATCH")?;
    state["state"]=json!("readback-verified");
    fs::write(&ledger,serde_json::to_vec(&state)?)?;
    Ok(ledger)
}
pub fn recover(source:&Path,hash:&str,project:&Path,media:&str)->Result<PathBuf>{
    verify(source,hash)?;let p:Value=serde_json::from_slice(&read(project,64*1024*1024)?)?;let app=env::var("WECHAT_APP_ID").map_err(|_|"WECHAT_ACCOUNT_NOT_CONFIGURED")?;let secret=env::var("WECHAT_APP_SECRET").map_err(|_|"WECHAT_ACCOUNT_NOT_CONFIGURED")?;let client=Client::builder().https_only(true).redirect(Policy::none()).timeout(Duration::from_secs(30)).build()?;let token=request(&client,"stable_token",Some(json!({"grant_type":"client_credential","appid":app,"secret":secret})),"")?["access_token"].as_str().ok_or("WECHAT_TOKEN_INVALID")?.to_owned();let rb=request(&client,"draft/get",Some(json!({"media_id":media})),&token)?;require(rb["news_item"][0]["title"].as_str()==p["title"].as_str()&&rb["news_item"][0]["content"].as_str().map(|x|!x.trim().is_empty()).unwrap_or(false),"WECHAT_DRAFT_READBACK_MISMATCH")?;let now=SystemTime::now().duration_since(UNIX_EPOCH)?;let folder=dir(source.join("wechat-ledger"),true)?;let out=json!({"schema":1,"state":"recovered-readback-verified","sha256":hash,"media_id":media,"created_at":now.as_millis(),"write_performed":true});let f=folder.join(format!("recovery-{}.json",now.as_millis()));put(&f,&serde_json::to_vec(&out)?)?;Ok(f)
}
