package com.palmrelay.mobile;
import java.net.*;
public final class BackgroundPolicyTest {
    private static void check(boolean x){if(!x)throw new AssertionError();}
    private static void blocked(String u){try{BackgroundPolicy.uri(u);}catch(IllegalArgumentException e){return;}throw new AssertionError("Accepted "+u);}
    public static void main(String[] args)throws Exception{
        URI origin=BackgroundPolicy.uri("https://example.org/test");
        check(BackgroundPolicy.sameOrigin(origin,BackgroundPolicy.uri("https://example.org/sub?x=1")));
        check(!BackgroundPolicy.sameOrigin(origin,BackgroundPolicy.uri("https://other.org/")));
        blocked("http://example.org/");blocked("https://user:pass@example.org/");blocked("https://127.0.0.1/");
        blocked("https://router.local/");blocked("https://[::1]/");blocked("https://example.org:444/");
        blocked("file:///sdcard/");blocked("https://example.org/\\bad");
        check(BackgroundPolicy.allowedDownloadRedirect(BackgroundPolicy.uri("https://github.com/a/release"),BackgroundPolicy.uri("https://release-assets.githubusercontent.com/a")));
        check(!BackgroundPolicy.allowedDownloadRedirect(origin,BackgroundPolicy.uri("https://release-assets.githubusercontent.com/a")));
        check(BackgroundPolicy.filename("Cutline-0.8.apk"));check(!BackgroundPolicy.filename("../file.apk"));check(!BackgroundPolicy.filename("a/file"));
        check(!BackgroundPolicy.filename("a..b"));check(BackgroundPolicy.checksum(""));check(!BackgroundPolicy.checksum("bad"));
        check(!BackgroundPolicy.isPublicAddress(InetAddress.getByName("127.0.0.1")));
        check(!BackgroundPolicy.isPublicAddress(InetAddress.getByName("192.168.1.1")));
        check(!BackgroundPolicy.isPublicAddress(InetAddress.getByName("10.0.0.1")));
        check(!BackgroundPolicy.isPublicAddress(InetAddress.getByName("100.64.0.1")));
        check(!BackgroundPolicy.isPublicAddress(InetAddress.getByName("fc00::1")));
        check(BackgroundPolicy.isPublicAddress(InetAddress.getByName("8.8.8.8")));
        System.out.println("PASS: approved URL, public address, redirects, filename and checksum policy");
    }
}
