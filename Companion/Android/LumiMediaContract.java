// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import com.fongmi.android.tv.bean.*;
import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.util.*;

/** Read-only metadata from the official, already evaluated Result and Vod models. */
public final class LumiMediaContract {
    private LumiMediaContract(){}
    public static void chooseQuality(Result result,Integer quality)throws IOException{
        if(quality==null)return;
        if(quality<0||quality>=result.getUrl().getValues().size()||result.getUrl().v(quality).isEmpty())
            throw failure("quality_unavailable","source_extract");
        // Choose before the official Source.fetch extractor, never export or reuse an unprocessed alternative URL.
        result.getUrl().set(quality);
    }
    public static void requireUnprotected(Result result)throws IOException{if(result!=null&&result.getDrm()!=null)throw failure("drm_required","parser_select");}
    static IOException failure(String code,String stage){
        return LumiPlayerEvidence.mark(new IOException(code),stage,code);
    }
    static Integer quality(Map<String,String> params)throws IOException{
        if(!params.containsKey("quality"))return null;
        String value=params.get("quality");
        if(value==null||!value.matches("0|[1-9][0-9]{0,2}"))throw failure("quality_unavailable","source_extract");
        int index=Integer.parseInt(value);
        if(index>=128)throw failure("quality_unavailable","source_extract");
        return index;
    }
    static String label(String text,String fallback,int max){
        if(text==null||text.trim().isEmpty()||text.length()>max||text.chars().anyMatch(Character::isISOControl)
                ||text.contains("://")||text.contains("?")&&text.contains("="))return fallback;
        return text;
    }
    static void mediaFields(Result result,JsonObject item){
        JsonArray qualities=new JsonArray();int total=result.getUrl().getValues().size();
        for(int i=0;i<Math.min(128,total);i++){
            if(result.getUrl().v(i).isEmpty())continue;
            JsonObject value=new JsonObject();value.addProperty("index",i);
            value.addProperty("name",label(result.getUrl().n(i),"清晰度 "+(i+1),128));qualities.add(value);
        }
        item.add("qualities",qualities);
        int selected=result.getUrl().getPosition();
        if(selected>=0&&selected<128&&selected<total&&!result.getUrl().v(selected).isEmpty())item.addProperty("qualityIndex",selected);
        String format=result.getFormat();
        if(format!=null&&format.matches("[A-Za-z0-9.+/_-]{1,96}"))item.addProperty("format",format);
        Long position=result.getPosition();if(position!=null&&position>=0&&position<=7L*24*60*60*1000)item.addProperty("position",position);
        String artwork=result.getArtwork();if(httpMedia(artwork))item.addProperty("artwork",artwork);
        item.addProperty("drmRequired",result.getDrm()!=null);
    }
    static boolean httpMedia(String value){
        if(value==null||value.isEmpty()||value.length()>32768||value.chars().anyMatch(Character::isISOControl))return false;
        try{
            URI u=URI.create(value);
            return ("http".equalsIgnoreCase(u.getScheme())||"https".equalsIgnoreCase(u.getScheme()))&&
              u.getHost()!=null&&u.getRawUserInfo()==null&&u.getPort()!=0&&u.getPort()<=65535;
        }catch(IllegalArgumentException malformed){return false;}
    }
    static JsonObject style(Style style){
        JsonObject item=new JsonObject();String type=style==null?"rect":style.getType();
        if(!Arrays.asList("rect","oval","list").contains(type))type="rect";
        float ratio=style==null?0.75f:style.getRatio();
        item.addProperty("type",type);item.addProperty("ratio",Float.isNaN(ratio)||Float.isInfinite(ratio)||ratio<0.1f||ratio>4f?0.75f:ratio);
        return item;
    }
    private static void comment(JsonArray items,Set<String> urls,String name,String url,String origin){
        if(items.size()>=128||!httpMedia(url)||url.length()>8192||!urls.add(url))return;
        JsonObject row=new JsonObject();row.addProperty("url",url);row.addProperty("name",label(name,"弹幕 "+(items.size()+1),128));
        row.addProperty("origin",origin);JsonArray origins=new JsonArray();origins.add(new JsonPrimitive(origin));row.add("origins",origins);items.add(row);
    }
    static JsonArray comments(Result result){return comments(result,"source");}
    static JsonArray comments(Result result,String origin){
        JsonArray items=new JsonArray();Set<String> urls=new LinkedHashSet<>();
        if(result.getDanmaku()!=null)for(Danmaku d:result.getDanmaku()){
            if(d==null||"parser".equals(origin)&&!LumiRemoteParser.publicMedia(d.getUrl()))continue;
            comment(items,urls,d.isNamed()?d.getName():"",d.getUrl(),origin);
        }
        return items;
    }
    // The actual official DanmakuAdapter accepts an array, a JSON-array string,
    // or a direct URL string. Only resulting URL/name values are interoperable.
    static JsonArray parserComments(JsonElement raw){
        JsonArray items=new JsonArray();Set<String> urls=new LinkedHashSet<>();
        if(raw==null||raw.isJsonNull())return items;
        try{
            if(raw.isJsonPrimitive()&&raw.getAsJsonPrimitive().isString()){
                String text=raw.getAsString().trim();
                if(text.startsWith("[")){
                    if(text.length()>1024*1024)return items;
                    raw=LumiRemoteParser.checkedJson("{\"items\":"+text+"}").get("items");
                }else{if(LumiRemoteParser.publicMedia(text))comment(items,urls,"",text,"parser");return items;}
            }
            if(raw.isJsonArray())for(JsonElement e:raw.getAsJsonArray()){
                if(e==null||!e.isJsonObject())continue;
                JsonObject row=e.getAsJsonObject();JsonElement v=row.get("url"),n=row.get("name");
                if(v==null||!v.isJsonPrimitive()||!v.getAsJsonPrimitive().isString())continue;
                String url=v.getAsString();
                if(!LumiRemoteParser.publicMedia(url))continue;
                comment(items,urls,n!=null&&n.isJsonPrimitive()&&n.getAsJsonPrimitive().isString()?n.getAsString():"",url,"parser");
            }
        }catch(Exception malformed){/* Optional parser metadata must not discard a valid media result. */}
        return items;
    }
    static JsonArray mergeComments(JsonArray... lists){
        Map<String,JsonObject> merged=new LinkedHashMap<>();
        for(JsonArray list:lists)if(list!=null)for(JsonElement e:list){
            if(e==null||!e.isJsonObject())continue;JsonObject row=e.getAsJsonObject();String url=row.get("url").getAsString();
            JsonObject existing=merged.get(url);
            if(existing==null){if(merged.size()<128)merged.put(url,row);continue;}
            JsonArray origins=existing.getAsJsonArray("origins");String origin=row.get("origin").getAsString();
            boolean has=false;for(JsonElement value:origins)if(origin.equals(value.getAsString()))has=true;
            if(!has)origins.add(new JsonPrimitive(origin));
        }
        JsonArray out=new JsonArray();for(JsonObject row:merged.values())out.add(row);return out;
    }
    static void cards(Result result,JsonObject item)throws IOException{
        JsonElement e=item.get("list");
        List<Vod> vods=result.getList();
        if(vods.isEmpty()&&(e==null||e.isJsonNull()))return;
        if(e==null||!e.isJsonArray()||e.getAsJsonArray().size()!=vods.size())throw new IOException("Bridge catalog schema");
        for(int i=0;i<vods.size();i++){
            Vod vod=vods.get(i);JsonObject row=e.getAsJsonArray().get(i).getAsJsonObject();JsonObject card=new JsonObject();
            card.addProperty("kind",vod.isAction()?"action":vod.isFolder()?"folder":"video");
            // An executable action command is never an interoperable remote card identifier.
            row.remove("action");row.remove("site");
            if(vod.isAction()){
                // A provider sometimes duplicates the command in its card ID or legacy playlist.
                // The receiver needs only a presentation row, not an executable command.
                row.addProperty("vod_id","action-card-"+i);row.remove("vod_play_from");row.remove("vod_play_url");row.remove("vodFlags");
            }
            Style style=vod.getStyle();
            String type=style==null?"rect":style.getType();if(!Arrays.asList("rect","oval","list").contains(type))type="rect";
            float ratio=style==null?0.75f:style.getRatio();
            card.addProperty("style",type);card.addProperty("ratio",Float.isNaN(ratio)||Float.isInfinite(ratio)||ratio<0.1f||ratio>4f?0.75f:ratio);
            row.add("bridge_card",card);
        }
    }
}
