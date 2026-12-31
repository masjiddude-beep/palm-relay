package com.palmrelay.mobile;

import java.util.Locale;
import java.util.regex.Pattern;

/** Conservative local heuristic for actual hit control labels, not enclosing page text. */
final class TapPolicy {
    static final int UNKNOWN=0, ROUTINE=1, REVIEW=-1;
    private static final Pattern SENSITIVE=Pattern.compile(
        "\\b(send|pay|payment|buy|purchase|delete|remove|uninstall|confirm|submit|install|allow|grant|permissions?|authorize|enable|disable|approve|password|transfer|subscribe|publish|post|share|call|clear|reset|order|accept|agree|checkout|credit|bank|refund|download\\s+anyway|keep\\s+anyway|unsafe|harmful|continue\\s+with|sign\\s*up|sign\\s*in|log\\s*in|sign\\s*out|log\\s*out|manage\\s+account|security\\s+settings)\\b");
    private static final Pattern CONFIRMATION=Pattern.compile("^(ok|yes|no|continue|cancel|proceed|done)[.!]?$");
    static int classify(String text,String description){
        int a=classifyOne(text),b=classifyOne(description);
        if(a==REVIEW||b==REVIEW)return REVIEW;
        return a==ROUTINE||b==ROUTINE?ROUTINE:UNKNOWN;
    }
    private static int classifyOne(String value){
        if(value==null)return UNKNOWN;
        String label=value.trim().replaceAll("\\s+"," ").toLowerCase(Locale.ROOT);
        // Descriptions of entire pages/messages are not control labels.
        if(label.isEmpty()||label.length()>120)return UNKNOWN;
        if(SENSITIVE.matcher(label).find()||CONFIRMATION.matcher(label).matches())return REVIEW;
        return ROUTINE;
    }
    private TapPolicy(){}
}
