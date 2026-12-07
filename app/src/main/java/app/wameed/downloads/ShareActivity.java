package app.wameed.downloads;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.net.URI;
import java.util.regex.*;
public final class ShareActivity extends Activity {
 private boolean permissionPending;
 private int dp(float x){return (int)(x*getResources().getDisplayMetrics().density+.5f);}
 private GradientDrawable shape(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
 @Override protected void onCreate(Bundle state){
  super.onCreate(state);getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
  CharSequence shared=getIntent().getCharSequenceExtra(Intent.EXTRA_TEXT);URI uri=null;
  if (Intent.ACTION_VIEW.equals(getIntent().getAction())) {
   uri = PlayerDownloadLink.resolve(getIntent());
   if (uri == null) {
    new AlertDialog.Builder(this).setMessage("تعذر العثور على رابط فيديو مباشر.")
     .setPositiveButton(android.R.string.ok, (dialog, which) -> finish())
     .setOnCancelListener(dialog -> finish()).show();
    return;
   }
   // A player download action already expresses the user's choice of video.
   if(state!=null && state.getBoolean("playerQueued")){openDownloads();return;}
   try {
    DownloadRequests.enqueue(this,uri.toASCIIString(),DownloadRequests.Option.ORIGINAL);
    playerQueued=true;
    permissionPending=DownloadNotifications.requestPermission(this);
    Toast.makeText(this,"أُضيفت الحلقة إلى التنزيلات",Toast.LENGTH_SHORT).show();
    if(!permissionPending)openDownloads();
   } catch(Exception error) {
    new AlertDialog.Builder(this).setMessage(DownloadRequests.error(error))
     .setPositiveButton(android.R.string.ok,(dialog,which)->finish()).setOnCancelListener(dialog->finish()).show();
   }
   return;
  }
  if(Intent.ACTION_SEND.equals(getIntent().getAction())&&shared!=null){Matcher m=Pattern.compile("https://[^\\s<>\\x22]+",Pattern.CASE_INSENSITIVE).matcher(shared);while(uri==null&&m.find())try{uri=MainActivity.https(m.group().replaceFirst("[).,;!\\]}>]+$",""));}catch(Exception ignored){}}
  if(uri==null){android.content.ClipData clip=getIntent().getClipData(); if(clip!=null) for(int i=0;i<clip.getItemCount() && uri==null;i++){android.content.ClipData.Item item=clip.getItemAt(i); try{uri=MainActivity.https(item.getUri()!=null?item.getUri().toString():String.valueOf(item.getText()));}catch(Exception ignored){}}}
  if(uri==null){new AlertDialog.Builder(this).setMessage("ما وصل رابط فيديو صالح. شارك رابط الفيديو من التطبيق الأصلي.").setPositiveButton(android.R.string.ok,(d,w)->finish()).setOnCancelListener(d->finish()).show();return;}
  String link=uri.toASCIIString();LinearLayout sheet=new LinearLayout(this);sheet.setOrientation(LinearLayout.VERTICAL);sheet.setPadding(dp(22),dp(12),dp(22),dp(22));sheet.setBackground(shape(0xfffffcf3,28));
  View handle=new View(this);handle.setBackground(shape(0xffd6d0c0,3));LinearLayout.LayoutParams grip=new LinearLayout.LayoutParams(dp(36),dp(4));grip.gravity=Gravity.CENTER_HORIZONTAL;grip.bottomMargin=dp(18);sheet.addView(handle,grip);
  TextView heading=new TextView(this);heading.setText("\u0648\u0645\u064a\u0636");heading.setTextColor(0xff191a18);heading.setTextSize(23);heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);heading.setGravity(Gravity.CENTER);sheet.addView(heading,new LinearLayout.LayoutParams(-1,dp(38)));
  TextView subtitle=new TextView(this);subtitle.setText("\u0627\u062e\u062a\u0631 \u0646\u0648\u0639 \u0627\u0644\u062a\u062d\u0645\u064a\u0644");subtitle.setTextColor(0xff6c6a61);subtitle.setTextSize(14);subtitle.setGravity(Gravity.CENTER);LinearLayout.LayoutParams sub=new LinearLayout.LayoutParams(-1,dp(32));sub.bottomMargin=dp(18);sheet.addView(subtitle,sub);
  addChoice(sheet,"\u25b6  \u0641\u064a\u062f\u064a\u0648","\u0641\u064a\u062f\u064a\u0648",0xffffcd26,0xff191a18,link,DownloadRequests.videoOption(this));
  addChoice(sheet,"\u266b  \u0635\u0648\u062a","\u0635\u0648\u062a",0xff20211e,Color.WHITE,link,DownloadRequests.Option.AUDIO);
  FrameLayout root=new FrameLayout(this);
  root.setBackgroundColor(0x80000000);
  root.setOnClickListener(v->finish());
  sheet.setClickable(true);
  root.addView(sheet,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
  setContentView(root);
  if(android.os.Build.VERSION.SDK_INT>=30){root.setOnApplyWindowInsetsListener((view,insets)->{
   Insets safe=insets.getInsets(WindowInsets.Type.systemBars());
   root.setPadding(safe.left,safe.top,safe.right,safe.bottom);return insets;
  });root.requestApplyInsets();}
 }
 private boolean playerQueued;
 @Override protected void onSaveInstanceState(Bundle state){state.putBoolean("playerQueued",playerQueued);super.onSaveInstanceState(state);}
 private void addChoice(LinearLayout sheet,String title,String description,int background,int text,String link,DownloadRequests.Option option){
  TextView button=new TextView(this);button.setText(title);button.setContentDescription(description);button.setTextSize(21);button.setTextColor(text);button.setTypeface(Typeface.DEFAULT,Typeface.BOLD);button.setGravity(Gravity.CENTER);button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22666666),shape(background,20),shape(Color.WHITE,20)));button.setClickable(true);button.setFocusable(true);
  if(!option.audio){String detail=option==DownloadRequests.Option.SMART?"\u0645\u062a\u0648\u0627\u0632\u0646 \u00b7 720p \u0639\u0646\u062f \u062a\u0648\u0641\u0631\u0647\u0627":"\u0623\u0639\u0644\u0649 \u062c\u0648\u062f\u0629 \u0645\u062a\u0627\u062d\u0629";android.text.SpannableString caption=new android.text.SpannableString(title+"\n"+detail);caption.setSpan(new android.text.style.RelativeSizeSpan(.60f),title.length()+1,caption.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);button.setText(caption);button.setContentDescription(description+", "+detail);}
  button.setAccessibilityDelegate(new View.AccessibilityDelegate(){@Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName("android.widget.Button");}});
  LinearLayout.LayoutParams layout=new LinearLayout.LayoutParams(-1,dp(68));layout.bottomMargin=dp(12);sheet.addView(button,layout);
  button.setOnClickListener(v->{button.setEnabled(false);try{DownloadRequests.enqueue(this,link,option);permissionPending=DownloadNotifications.requestPermission(this);Toast.makeText(this,"\u0623\u064f\u0636\u064a\u0641 \u0625\u0644\u0649 \u0627\u0644\u062a\u062d\u0645\u064a\u0644\u0627\u062a",Toast.LENGTH_SHORT).show();if(!permissionPending)openDownloads();}catch(Exception e){button.setEnabled(true);Toast.makeText(this,DownloadRequests.error(e),Toast.LENGTH_LONG).show();}});
 }
 @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results){super.onRequestPermissionsResult(requestCode,permissions,results);if(requestCode==DownloadNotifications.REQUEST)openDownloads();}
 private void openDownloads(){startActivity(new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_files",true));finish();}

}

