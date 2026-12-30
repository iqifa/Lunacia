package cn.qingyan.chat;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Transient signals only. A result title, total duration or "play" button is not a playback signal. */
final class MediaEvidence {
    private static final Pattern STAMP=Pattern.compile("^(?:(\\d{1,2}):)?(\\d{1,2}):([0-5]\\d)(?:\\s*/\\s*\\d{1,2}(?::\\d{2}){1,2})?$");
    private static final Pattern BLOCKED=Pattern.compile(
            "(?:发送|转账|付款|支付|收款|购买|下单|打赏|领券|充[钱值]|续费|开通|订购|提现|红包|投币|送礼|"
            +"确认(操作|订单|提交|授权|删除|转账|付款|支付|发送)?$|同意|允许|授权|准许|拒绝|安装|卸载|删除|"
            +"清除|登[录陆]|退出账号|注册|验证码|验证码登录|密[码钥]|发布|投稿|转发|分享给|私信|拨[打号]|"
            +"\\b(send|pay|buy|purchase|subscribe|transfer|order now|confirm|allow|authorize|install|remove|delete|"
            +"post|publish|share|password|passcode|sign in|log in|log out)\\b)",Pattern.CASE_INSENSITIVE);
    boolean pause, searchField;
    int progress=-1;
    String clock="";

    static boolean sensitive(String text) {
        return text==null || BLOCKED.matcher(text.replaceAll("[\\p{Cf}]","")).find()
                || BLOCKED.matcher(text.replaceAll("\\s+","")).find();
    }

    static boolean isSearch(String label,String tag) {
        return (label+" "+tag).toLowerCase(Locale.ROOT).matches(".*(搜索|搜一搜|查找|search|query_input).*");
    }

    static String skill(String label,String tag) {
        if (tag==null || !tag.matches("[A-Za-z_][A-Za-z_0-9]{1,79}") || sensitive(label)) return "";
        if (label.matches("(?i)^(?:播放|开始播放|继续播放|play|resume)$")) return "play";
        if (label.matches("(?i)^(?:搜索|搜一搜|查找|search)$") && isSearch("",tag)) return "search_box";
        return "";
    }

    void see(String tag,String label,boolean clickable,boolean editable) {
        if (clickable && label.matches("(?i)^(?:暂停|暂停播放|暂停视频|暂停音乐|pause|pause playback)$")) pause=true;
        if (editable && isSearch(label,tag)) searchField=true;
        if (tag==null || !tag.toLowerCase(Locale.ROOT).matches(".*(current_time|time_current|player_progress|elapsed|play_time|played_time|position|seekbar).*")) return;
        Matcher m=STAMP.matcher(label);
        if (!m.matches()) return;
        int min=Integer.parseInt(m.group(2)), hours=m.group(1)==null?0:Integer.parseInt(m.group(1));
        if (min>=60 && hours!=0) return;
        progress=hours*3600+min*60+Integer.parseInt(m.group(3));
        clock=tag;
    }

    String proof(MediaEvidence earlier,long ms,boolean sound) {
        if (sound) return "active_audio";
        if (earlier!=null && earlier.progress>=0 && clock.equals(earlier.clock) && progress>earlier.progress
                && ms>=1000 && progress-earlier.progress<=ms/1000*3+2) return "advancing";
        return pause?"pause_control":"";
    }

    static boolean audible(byte[] raw,int size) {
        if (raw==null || size<16000 || size>raw.length || size%2!=0) return false;
        int count=0;
        for (int i=0;i<size;i+=2) {
            int n=(raw[i]&255)|(raw[i+1]<<8);
            if (Math.abs(n)>80 && ++count>=size/200) return true;
        }
        return false;
    }
}
