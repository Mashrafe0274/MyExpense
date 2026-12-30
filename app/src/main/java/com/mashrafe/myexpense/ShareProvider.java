package com.mashrafe.myexpense;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * Minimal provider for sharing report/backup files (PDF/CSV/JSON/PNG)
 * from cache or internal files without storage permission.
 * Authority: <package>.fileprovider (see AndroidManifest).
 * uriFor() supports files directly in cacheDir, cacheDir/reports,
 * filesDir and filesDir/reports; anything else is shared by name
 * from cacheDir (copy it there first).
 */
public class ShareProvider extends ContentProvider {
    @Override public boolean onCreate(){ return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)
            throws FileNotFoundException {
        List<String> seg=uri.getPathSegments();
        if(seg==null||seg.isEmpty()) throw new FileNotFoundException("bad uri");
        for(String s:seg)
            if(s==null||s.contains("..")||s.contains("/"))
                throw new FileNotFoundException("bad name");
        Context ctx=getContext();
        File f;
        if(seg.size()>=2&&"reports".equals(seg.get(0))){
            f=new File(new File(ctx.getCacheDir(),"reports"),seg.get(1));
            if(!f.exists()) f=new File(new File(ctx.getFilesDir(),"reports"),seg.get(1));
        }else{
            f=new File(ctx.getCacheDir(),seg.get(seg.size()-1));
            if(!f.exists()) f=new File(ctx.getFilesDir(),seg.get(seg.size()-1));
        }
        if(!f.exists()||!f.isFile()) throw new FileNotFoundException(uri.toString());
        return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri){
        String name=uri.getLastPathSegment();
        return mimeFor(name==null?"":name);
    }
    public static String mimeFor(String fileName){
        String n=fileName.toLowerCase(java.util.Locale.US);
        if(n.endsWith(".pdf")) return "application/pdf";
        if(n.endsWith(".csv")) return "text/csv";
        if(n.endsWith(".json")) return "application/json";
        if(n.endsWith(".png")) return "image/png";
        if(n.endsWith(".jpg")||n.endsWith(".jpeg")) return "image/jpeg";
        if(n.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o){ return null; }
    @Override public Uri insert(Uri u,ContentValues v){ return null; }
    @Override public int delete(Uri u,String s,String[] a){ return 0; }
    @Override public int update(Uri u,ContentValues v,String s,String[] a){ return 0; }

    public static Uri uriFor(Context ctx,File f){
        Uri.Builder b=new Uri.Builder().scheme("content")
                .authority(ctx.getPackageName()+".fileprovider");
        File parent=f.getParentFile();
        if(parent!=null&&"reports".equals(parent.getName()))
            b.appendPath("reports");
        return b.appendPath(f.getName()).build();
    }

    /** Ready-to-start share intent (wrap in Intent.createChooser). */
    public static Intent shareFileIntent(Context ctx,File f,String title){
        Intent i=new Intent(Intent.ACTION_SEND);
        i.setType(mimeFor(f.getName()));
        i.putExtra(Intent.EXTRA_STREAM,uriFor(ctx,f));
        if(title!=null&&!title.isEmpty()) i.putExtra(Intent.EXTRA_SUBJECT,title);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        return i;
    }
}
