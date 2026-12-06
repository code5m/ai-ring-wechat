import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** 面向使用者的发送故障说明；按请求阶段区分是否可能已写入。 */
final class SendErrors {
    static ObjectNode describe(String raw,boolean writing){
        String message=raw==null?"":raw,code="SEND_FAILED",title="操作未完成",reason="本地校验或服务请求失败。",action="保留工程和错误信息，核对本地服务后再处理。";boolean retry=true;
        if(message.equals("invalid session")){
            code="SESSION_EXPIRED";title="工作台连接已过期";reason="本地服务已重启，当前页面仍使用旧连接，本次操作没有提交。";action="先点击顶部保存工程，再刷新工作台并重新载入稿件；不要继续等待旧页面。";
        }else if(message.contains("40164")||message.contains("WECHAT_IP_NOT_WHITELISTED")){
            code="40164";title="出口 IP 未加入公众号白名单";
            var matcher=java.util.regex.Pattern.compile("(?<![0-9.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9.])").matcher(message);String ip=matcher.find()?matcher.group():"微信错误信息中显示的出口 IP";
            reason="微信拒绝了当前出口 IP："+ip+"。";
            action="请公众号管理员登录 mp.weixin.qq.com，在设置与开发相关的开发接口配置中找到 IP 白名单，添加 "+ip+"，保留已有 IP 并保存；如需扫码，由管理员确认。完成后返回本页重新发送。出口 IP 变化时需要再次更新。";
        }else if(message.contains("WECHAT_ACCOUNT_NOT_CONFIGURED")){
            code="ACCOUNT_NOT_CONFIGURED";title="公众号账号尚未配置";reason="本地服务没有读取到公众号 AppID 或 AppSecret。";action="由本机配置人员检查本地账号配置或钥匙串，再启动工作台。不要把 AppSecret 填进正文或发给他人。";
        }else if(message.contains("40013")||message.contains("40125")){
            code=message.contains("40013")?"40013":"40125";title="公众号凭据不正确";reason="微信未接受当前账号的 AppID 或 AppSecret。";action="请管理员核对 AI响铃账号对应的凭据，更新本地安全配置后重新启动服务，再尝试发送。";
        }else if(message.contains("40001")||message.contains("42001")||message.contains("WECHAT_TOKEN_INVALID")){
            code="TOKEN_INVALID";title="微信访问凭证无效或已过期";reason="本次请求使用的微信访问凭证未被接受。";action="先核对草稿箱和发送回执；如尚未创建，重新发送会重新获取凭证。若仍失败，检查本地账号配置及其他工具是否在刷新凭证。";
        }else if(message.contains("48001")){
            code="48001";title="当前账号没有接口权限";reason="微信拒绝了当前账号调用此接口。";action="请管理员在公众号后台检查账号类型、认证状态及草稿和素材接口权限。权限补齐后再发送。";
        }else if(message.contains("45009")){
            code="45009";title="微信接口调用额度不足";reason="当前账号的微信接口调用次数已达到限制。";action="在公众号后台检查接口额度，等待恢复后再试；不要连续点击重发。";
        }else if(message.contains("WECHAT_ACCOUNT_MISMATCH")){
            code="ACCOUNT_MISMATCH";title="公众号账号与目标不一致";reason="当前配置的账号未核验为 AI响铃。";action="请核对本地绑定账号，确认目标公众号后再发送。";
        }else if(message.contains("相同标题")||message.contains("DUPLICATE")){
            code="DUPLICATE";title="草稿箱发现重复候选";reason="已有草稿标题或原文链接与当前文章匹配。";action="先到公众号草稿箱查找已有文章，核对是否为本篇。不要通过改标题绕过检查；需要更新已有稿件时，应先明确更新目标。";retry=false;
        }else if(message.contains("已有发送记录")||message.contains("OUTCOME_UNKNOWN")||message.contains("发送未获完整确认")||message.contains("WECHAT_SEND_NEEDS_REVIEW")){
            code="NEEDS_REVIEW";title="已有发送记录，需要核对结果";reason="上一次可能已经创建草稿，但尚未取得完整成功确认。";action="先查微信草稿箱及本地发送回执，按标题和时间定位。已有 media_id 时应读回恢复，不要再次新增。需要本机维护人员协助核对回执。";retry=false;
        }else if(message.contains("expected four")||message.contains("embedded PNG")||message.contains("封面作为正文首图")||message.contains("project images")){
            code="IMAGE_INPUT";title="封面或正文图片不符合要求";reason="当前发送流程要求 PNG 封面及四张内嵌 PNG 正文图，不能额外插入封面作为第五张正文图。";action="返回编辑，使用侧栏一键适配图片尺寸，补齐四张正文图，并关闭“将封面作为正文首图”；重新预览确认后发送。";
        }else if(message.contains("title required")||message.contains("expected V2")||message.contains("active/embedded")||message.contains("active image")){
            code="PROJECT_INPUT";title="当前工程未通过校验";reason="标题、工程格式或正文中存在不支持的内容。";action="返回编辑检查标题和正文，清理脚本或嵌入内容，保存工程后重新预览确认。";
        }else if(message.contains("parent conflict")||message.contains("self parent")){
            code="VERSION_CONFLICT";title="稿件版本关联冲突";reason="当前编辑稿与服务选中的原包版本关联不一致。";action="先保存当前工程，再回到第 1 步选中对应稿件并导入保存的工程；重新预览后发送。避免在多个标签页同时切换不同稿件。";
        }else if(message.contains("WECHAT_TRANSPORT")||message.contains("WECHAT_HTTP")||message.contains("WECHAT_SCAN")){
            code="WECHAT_CONNECTION";title="微信连接或草稿盘点未完成";reason="网络超时、微信服务异常，或盘点过程中草稿箱发生变化。";action="检查网络后稍候重试；如果已经开始创建草稿，必须先查草稿箱和回执，不能直接再次新增。";
        }else if(message.contains("WECHAT_API_")){
            var number=java.util.regex.Pattern.compile("WECHAT_API_([0-9]+)").matcher(message);code=number.find()?number.group(1):"WECHAT_API";title="微信接口拒绝请求";reason="微信返回错误码 "+code+"。";action="保留错误码，核对公众号后台权限、素材和内容限制；交给本机维护人员定位。确认未创建后再重试。";
        }
        String state=writing?"结果待核对，可能已创建草稿":"本次尚未进入草稿创建步骤";
        if(code.equals("NEEDS_REVIEW")||code.equals("DUPLICATE"))state="本次未重复创建；已有记录或草稿需要核对";
        if(writing){retry=false;action+=" 当前已进入发送阶段，请先核对草稿箱与回执。";}
        return new ObjectNode(Project.JSON.getNodeFactory()).put("code",code).put("title",title).put("reason",reason).put("action",action).put("write_status",state).put("retryable",retry).put("message",title+"："+reason+" "+action+" "+state+"。");
    }
    static ArrayNode help(){ArrayNode list=Project.JSON.createArrayNode();for(String example:new String[]{"WECHAT_IP_NOT_WHITELISTED:微信返回的IP","WECHAT_ACCOUNT_NOT_CONFIGURED","WECHAT_API_40125","WECHAT_API_40001","WECHAT_API_48001","WECHAT_API_45009","DUPLICATE","WECHAT_SEND_NEEDS_REVIEW","expected four project images","parent conflict","WECHAT_TRANSPORT_FAILED"})list.add(describe(example,false));return list;}
}
