package com.palmrelay.mobile;
public final class ReleaseUpdatePolicyTest {
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        String apk=ReleaseUpdatePolicy.REPO+"/releases/download/mobile-v2.0.1/PalmRelay.apk";
        String manifest=ReleaseUpdatePolicy.REPO+"/releases/download/mobile-v2.0.1/PalmRelay-update.json";
        String hash="a".repeat(64),pkg=ReleaseUpdatePolicy.PACKAGE;
        check(ReleaseUpdatePolicy.valid(20010,20011,"2.0.1",pkg,apk,hash));
        check(!ReleaseUpdatePolicy.valid(20010,20010,"2.0.1",pkg,apk,hash));
        check(!ReleaseUpdatePolicy.valid(20010,20009,"2.0.1",pkg,apk,hash));
        check(!ReleaseUpdatePolicy.valid(20010,20011,"2.0.1","com.other.app",apk,hash));
        check(!ReleaseUpdatePolicy.valid(20010,20011,"2.0.2",pkg,apk,hash));
        check(!ReleaseUpdatePolicy.valid(20010,20011,"2.0.1",pkg,apk,"bad"));
        check(!ReleaseUpdatePolicy.valid(20010,20011,"2.0.1",pkg,"https://evil.example/PalmRelay.apk",hash));
        check(ReleaseUpdatePolicy.trustedDownload(ReleaseUpdatePolicy.MANIFEST));
        check(ReleaseUpdatePolicy.trustedDownload(manifest));
        check(ReleaseUpdatePolicy.trustedDownload(apk));
        check(ReleaseUpdatePolicy.trustedDownload("https://release-assets.githubusercontent.com/asset?token=public-signed-url"));
        check(!ReleaseUpdatePolicy.trustedDownload("http://github.com/masjiddude-beep/palm-relay/releases/latest/download/PalmRelay-update.json"));
        check(!ReleaseUpdatePolicy.trustedDownload("https://github.com.evil.example/download"));
        check(!ReleaseUpdatePolicy.trustedDownload("https://github.com:4444/masjiddude-beep/palm-relay/releases/latest/download/PalmRelay-update.json"));
        check(!ReleaseUpdatePolicy.trustedDownload("https://username@release-assets.githubusercontent.com/asset"));
        check(!ReleaseUpdatePolicy.trustedDownload("https://github.com/other/repo/releases/download/mobile-v2.0.1/PalmRelay.apk"));
        check(!ReleaseUpdatePolicy.trustedDownload("https://evil.example/asset"));
        System.out.println("PASS: release source allowlist, version, package, checksum and redirect rules (17 cases)");
    }
}
