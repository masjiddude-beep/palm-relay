package com.palmrelay.mobile;

import java.net.URI;

/** One fixed public release channel; no credentials or arbitrary update hosts. */
final class ReleaseUpdatePolicy {
    static final String PACKAGE="com.palmrelay.mobile";
    static final String REPO="https://github.com/masjiddude-beep/palm-relay";
    static final String MANIFEST=REPO+"/releases/latest/download/PalmRelay-update.json";

    static boolean valid(long installed,long next,String version,String pkg,String url,String hash){
        return installed>=0 && next>installed && next<=Integer.MAX_VALUE
                && version!=null && version.matches("[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}")
                && PACKAGE.equals(pkg) && hash!=null && hash.matches("[a-f0-9]{64}")
                && (REPO+"/releases/download/mobile-v"+version+"/PalmRelay.apk").equals(url);
    }

    static boolean trustedDownload(String raw){
        try{
            URI u=new URI(raw);
            if(!"https".equals(u.getScheme())||u.getUserInfo()!=null||u.getFragment()!=null
                    ||(u.getPort()!=-1&&u.getPort()!=443)||raw.contains("\\"))return false;
            String host=u.getHost();
            if("github.com".equals(host))return u.getQuery()==null
                    && (MANIFEST.equals(raw)||raw.matches(REPO.replace(".","\\.")+"/releases/download/mobile-v[0-9]{1,5}\\.[0-9]{1,5}\\.[0-9]{1,5}/(PalmRelay\\.apk|PalmRelay-update\\.json)"));
            // GitHub's signed release-asset redirects. No auth headers are sent.
            return "release-assets.githubusercontent.com".equals(host)
                    || "objects.githubusercontent.com".equals(host)
                    || "github-releases.githubusercontent.com".equals(host);
        }catch(Exception e){return false;}
    }
}
