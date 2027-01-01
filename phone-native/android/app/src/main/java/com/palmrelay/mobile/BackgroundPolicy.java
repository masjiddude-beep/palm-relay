package com.palmrelay.mobile;

import java.net.*;
import java.util.Locale;

/** No local addresses, credentials, non-HTTPS, arbitrary ports or path traversal. */
final class BackgroundPolicy {
    static final long MAX_BYTES=100L*1024*1024;
    static final long DOWNLOAD_MS=105000L, BROWSER_MS=600000L;
    static final String SCREEN_PACKAGE="com.palmrelay.mobile.background";
    static URI uri(String value){
        if(value==null||value.length()>800||value.matches(".*[\\p{Cntrl}\\s\\\\].*"))throw new IllegalArgumentException("Invalid URL");
        try{
            URI u=new URI(value);
            String h=u.getHost();
            if(!"https".equalsIgnoreCase(u.getScheme())||u.getUserInfo()!=null||h==null||u.getPort()!=-1&&u.getPort()!=443||!hostAllowed(h))throw new IllegalArgumentException("HTTPS public host required");
            return u;
        }catch(URISyntaxException e){throw new IllegalArgumentException("Invalid URL");}
    }
    private static boolean hostAllowed(String name){
        String h=name.toLowerCase(Locale.ROOT);
        return h.length()<=253&&h.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+")&&
            !h.matches("[0-9.]+")&&!h.endsWith(".local")&&!h.endsWith(".localhost")&&!h.endsWith(".internal")&&!h.endsWith(".lan")&&!h.endsWith(".home")&&!h.endsWith(".test")&&!h.endsWith(".invalid");
    }
    static boolean sameOrigin(URI initial,URI next){return initial.getHost().equalsIgnoreCase(next.getHost());}
    static boolean allowedDownloadRedirect(URI initial,URI next){
        return sameOrigin(initial,next)||("github.com".equalsIgnoreCase(initial.getHost())&&
            ("release-assets.githubusercontent.com".equalsIgnoreCase(next.getHost())||"objects.githubusercontent.com".equalsIgnoreCase(next.getHost())));
    }
    static boolean filename(String name){return name!=null&&name.matches("[A-Za-z0-9][A-Za-z0-9._ -]{0,119}")&&!name.endsWith(".")&&!name.endsWith(" ")&&!name.contains("..");}
    static boolean checksum(String s){return s!=null&&(s.isEmpty()||s.matches("[a-f0-9]{64}"));}
    static boolean isPublicAddress(InetAddress a){
        if(a.isAnyLocalAddress()||a.isLoopbackAddress()||a.isLinkLocalAddress()||a.isSiteLocalAddress()||a.isMulticastAddress())return false;
        byte[] b=a.getAddress();int first=b[0]&255;
        if(b.length==4){int second=b[1]&255;
            return first!=0&&first!=127&&first<224&&!(first==100&&second>=64&&second<=127)&&!(first==169&&second==254)&&!(first==198&&(second==18||second==19));
        }
        return b.length==16&&(first&0xfe)!=0xfc&&first!=0xff;
    }
    static void checkPublicDns(URI u)throws Exception{
        InetAddress[] addresses=InetAddress.getAllByName(u.getHost());
        if(addresses.length==0)throw new SecurityException();
        for(InetAddress a:addresses)if(!isPublicAddress(a))throw new SecurityException();
    }
    private BackgroundPolicy(){}
}
