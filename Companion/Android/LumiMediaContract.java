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
    static void cards(Result result,JsonObject item)throws IOException{
        JsonElement e=item.get("list");
        List<Vod> vods=result.getList();
        if(vods.isEmpty()&&(e==null||e.isJsonNull()))return;
        if(e==null||!e.isJsonArray()||e.getAsJsonArray().size()!=vods.size())throw new IOException("Bridge catalog schema");
        for(int i=0;i<vods.size();i++){
            Vod vod=vods.get(i);JsonObject row=e.getAsJsonArray().get(i).getAsJsonObject();JsonObject card=new JsonObject();
            card.addProperty("kind",vod.isAction()?"action":vod.isFolder()?"folder":"video");
            // An executable action command is never an interoperable remote card identifier.
            row.remove("action");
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
