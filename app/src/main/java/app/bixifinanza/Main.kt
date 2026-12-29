package app.bixifinanza
import android.app.*
import android.appwidget.*
import android.app.job.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.*
import android.os.*
import android.view.*
import android.widget.*
import org.json.*
import java.io.*
import java.net.*
import java.text.*
import java.util.*
import kotlin.concurrent.thread

data class Item(var symbol:String,var name:String,var price:Double=Double.NaN,var prev:Double=Double.NaN,var currency:String="EUR",var market:String="",var time:Long=0,var error:String="",var closes:List<Double> = emptyList(),var source:String="YAHOO",var varPct:Double=Double.NaN)
object Store{
 fun prefs(c:Context)=c.getSharedPreferences("bixi",Context.MODE_PRIVATE)
 fun load(c:Context):MutableList<Item>{
  val s=prefs(c).getString("items",null)
  if(s==null) return mutableListOf()
  val a=JSONArray(s); val out=mutableListOf<Item>()
  for(i in 0 until a.length()){val o=a.getJSONObject(i);out.add(Item(o.optString("symbol"),o.optString("name"),o.optDouble("price",Double.NaN),o.optDouble("prev",Double.NaN),o.optString("currency","EUR"),o.optString("market"),o.optLong("time"),o.optString("error"),o.optJSONArray("closes")?.let{arr->List(arr.length()){arr.optDouble(it)}}?:emptyList(),o.optString("source","YAHOO"),o.optDouble("varPct",Double.NaN)))}
  // Migrazione: VUAA deve essere Milano EUR, non Londra USD
  out.forEach{if(it.symbol=="VUAA.L"||it.symbol=="IE00BFMXXD54"){it.symbol="VUAA.MI";it.currency="EUR";it.market="Milan";it.price=Double.NaN;it.prev=Double.NaN;it.varPct=Double.NaN;it.closes=emptyList()}}
  return out
 }
 fun save(c:Context,items:List<Item>){
  val a=JSONArray();items.forEach{val o=JSONObject();o.put("symbol",it.symbol);o.put("name",it.name);if(!it.price.isNaN())o.put("price",it.price);if(!it.prev.isNaN())o.put("prev",it.prev);o.put("currency",it.currency);o.put("market",it.market);o.put("time",it.time);o.put("error",it.error);o.put("closes",JSONArray(it.closes));o.put("source",it.source);if(!it.varPct.isNaN())o.put("varPct",it.varPct);a.put(o)}
  prefs(c).edit().putString("items",a.toString()).apply()
 }
}
fun period(c:Context)=Store.prefs(c).getString("period","1G")?:"1G"
// Pallino widget: verde solo se ogni fonte presente (Yahoo/Borsa Italiana) ha risposto
// con successo da poco e nessun titolo è in errore. Soglia 45 min: il widget si aggiorna
// ogni 30 min, quindi oltre vuol dire che gli aggiornamenti si sono fermati (rete, blocco,
// Doze). Di notte/weekend la fetch riesce lo stesso con l'ultima chiusura: resta verde.
object Fresh{
 const val MAX_AGE_MS=45L*60*1000
 fun mark(c:Context,items:List<Item>){
  val e=Store.prefs(c).edit();val now=System.currentTimeMillis()
  items.map{it.source}.distinct().forEach{src->
   if(items.filter{it.source==src}.all{it.error.isBlank()&&!it.price.isNaN()})e.putLong("lastOk_$src",now)
  }
  e.apply()
 }
 fun isFresh(c:Context,items:List<Item>):Boolean{
  if(items.isEmpty()||items.any{it.error.isNotBlank()||it.price.isNaN()})return false
  val now=System.currentTimeMillis()
  return items.map{it.source}.distinct().all{src->
   val t=Store.prefs(c).getLong("lastOk_$src",0);t>0&&now-t<=MAX_AGE_MS
  }
 }
}
fun tickerOf(it:Item):String{
 if(it.source=="MOT"){val m=Regex("""([0-9]+[.,][0-9]+)%\s*[A-Za-z]{3}([0-9]{2})""").find(it.name);if(m!=null)return "BTP "+m.groupValues[2]+" "+m.groupValues[1].replace(".",",")+"%";return "BTP"}
 return it.symbol.substringBefore(".").uppercase()
}
fun badgeOf(it:Item)=when{it.source=="MOT"->"BTP";it.name.contains("ETF",true)||it.name.contains("UCITS",true)->"ETF";else->"Azione"}
fun subOf(it:Item):String{
 if(it.error.isNotBlank()&&it.price.isNaN())return it.error
 if(it.source=="MOT")return it.name
 val n=it.name.replace(Regex("""\s+""")," ").trim()
 return if(n.equals(tickerOf(it),true)) it.symbol else n
}
var currentPeriod="1G"
object Yahoo{
 fun get(url:String):String{val c=URL(url).openConnection() as HttpURLConnection;c.setRequestProperty("User-Agent","Mozilla/5.0");c.connectTimeout=8000;c.readTimeout=8000;return c.inputStream.bufferedReader().readText()}
 fun quotes(q:String):List<JSONObject>{val j=JSONObject(get("https://query1.finance.yahoo.com/v1/finance/search?q="+URLEncoder.encode(q,"UTF-8")));val a=j.optJSONArray("quotes")?:return emptyList();return List(a.length()){a.getJSONObject(it)}}
 fun pick(list:List<JSONObject>):String?{
  val syms=list.map{it.optString("symbol")}.filter{it.isNotBlank()}
  return syms.firstOrNull{it.endsWith(".MI")}?:syms.firstOrNull{it.endsWith(".DE")||it.endsWith(".SG")||it.endsWith(".PA")||it.endsWith(".AS")}?:syms.firstOrNull()
 }
 fun resolve(q:String):String?{
  if(q=="VUAA.L"||q=="IE00BFMXXD54")return "VUAA.MI"
  if(!q.contains(".")&&!q.matches(Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]"))){
   // Ticker nudo (es. VUAA): preferisci quotazione Milano EUR
   try{val list=quotes(q);pick(list)?.let{if(it.endsWith(".MI"))return it}}catch(e:Exception){}
   return q
  }
  if(!q.matches(Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]"))) return q
  val first=quotes(q);if(first.isEmpty())return null
  pick(first)?.let{if(it.endsWith(".MI"))return it}
  // longname (non shortname troncato) ritrova la quotazione .MI
  val names=listOf(first[0].optString("longname"),first[0].optString("shortname")).filter{it.isNotBlank()}
  for(name in names){val byName=quotes(name);pick(byName)?.let{if(it.endsWith(".MI"))return it}}
  return pick(first)
 }
 fun fetch(item:Item){
  try{
   val sym=resolve(item.symbol) ?: throw Exception("Nessuna quotazione Yahoo per questo ISIN")
   val enc=URLEncoder.encode(sym,"UTF-8")
   val range=when(currentPeriod){"1S"->"5d&interval=30m";"1M"->"1mo&interval=1d";"1A"->"1y&interval=1wk";else->"1d&interval=5m"}
   val j=JSONObject(get("https://query1.finance.yahoo.com/v8/finance/chart/$enc?range=$range"))
   val r=j.getJSONObject("chart").getJSONArray("result").getJSONObject(0)
   val m=r.getJSONObject("meta")
   item.symbol=sym;item.price=m.optDouble("regularMarketPrice");item.prev=m.optDouble("chartPreviousClose",m.optDouble("previousClose",Double.NaN))
   item.currency=m.optString("currency","EUR");item.market=m.optString("fullExchangeName",m.optString("exchangeName"));item.time=m.optLong("regularMarketTime")*1000
   if(item.name.isBlank()||item.name==item.symbol||item.name.equals(sym.substringBefore("."),true)) item.name=m.optString("longName",m.optString("shortName",sym))
   val closes=r.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0)?.optJSONArray("close")
   item.closes=if(closes==null) emptyList() else List(closes.length()){closes.optDouble(it)}.filter{!it.isNaN()&&it>0}
   item.varPct=if(currentPeriod!="1G"&&item.closes.size>1&&item.closes.first()>0)(item.price-item.closes.first())/item.closes.first()*100 else Double.NaN;item.error=""
  }catch(e:Exception){item.error=e.message?:"Errore quotazione"}
 }
}

object Mot{
 fun text(html:String):String=html.replace(Regex("(?is)<script.*?</script>|<style.*?</style>")," ").replace(Regex("<[^>]+>"),"|").replace("&nbsp;"," ").replace(Regex("[ \t]+")," ")
 fun after(t:String,label:String):String?{val i=t.indexOf(label);if(i<0)return null;return t.substring(i+label.length).split("|").map{it.trim()}.firstOrNull{it.isNotBlank()}}
 fun num(v:String?):Double=v?.replace(".","")?.replace(",",".")?.toDoubleOrNull()?:Double.NaN
 fun fetch(item:Item){
  try{
   val isin=item.symbol.trim().uppercase()
   if(!isin.matches(Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]"))) throw Exception("Per BTP serve ISIN")
   val html=Yahoo.get("https://www.borsaitaliana.it/borsa/obbligazioni/mot/btp/dati-completi.html?isin="+URLEncoder.encode(isin,"UTF-8"))
   val t=text(html)
   if(!t.contains(isin)) throw Exception("ISIN non presente nella pagina Borsa Italiana")
   val price=num(after(t,"Prezzo Ultimo Contratto"))
   val varPct=num(after(t,"Var %"))
   val dateStr=after(t,"Data - Ora Ultimo Contratto")?:""
   val time=try{SimpleDateFormat("dd/MM/yy - HH.mm.ss",Locale.ITALY).parse(dateStr)?.time?:0L}catch(e:Exception){0L}
   if(price.isNaN()||price<=0||price>1000) throw Exception("Prezzo BTP non plausibile")
   if(time<=0) throw Exception("Data ultimo contratto non leggibile")
   item.symbol=isin;item.price=price;item.varPct=varPct;item.prev=Double.NaN;item.currency="EUR";item.market="MOT";item.time=time
   val nome=after(t,"Nome");if((item.name.isBlank()||item.name==item.symbol)&&!nome.isNullOrBlank())item.name=nome
   if(item.closes.lastOrNull()!=price) item.closes=(item.closes+price).takeLast(60)
   item.error=""
  }catch(e:Exception){item.error=e.message?:"Errore Borsa Italiana"}
 }
}
fun fetchItem(item:Item){if(item.source=="MOT")Mot.fetch(item)else Yahoo.fetch(item)}
fun fmtPrice(it:Item):String{if(it.price.isNaN())return "—";val v=String.format(Locale.ITALY,"%,.2f",it.price);return when{it.source=="MOT"->v;it.currency=="EUR"->"€"+v;else->it.currency+" "+v}}
fun changePct(it:Item):Double=if(!it.varPct.isNaN())it.varPct else if(it.price.isNaN()||it.prev.isNaN()||it.prev==0.0)Double.NaN else (it.price-it.prev)/it.prev*100
fun fmtChange(it:Item):String{val p=changePct(it);if(p.isNaN())return "—";return (if(p>=0)"+" else "")+String.format(Locale.ITALY,"%.2f%%",p)}


object RefreshScheduler{
 fun minutes(c:Context)=Store.prefs(c).getInt("refreshMinutes",30)
 fun schedule(c:Context){
  try{
  val js=c.getSystemService(JobScheduler::class.java);val mins=minutes(c)
  if(mins<=0){js.cancel(77);return}
  val ms=mins*60_000L
  if(js.getPendingJob(77)?.intervalMillis==ms)return
  val job=JobInfo.Builder(77,ComponentName(c,RefreshJobService::class.java))
   .setPeriodic(ms,5*60_000L).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build()
  js.schedule(job)
  }catch(e:Exception){}
 }
 fun manual(c:Context){
  try{
   Store.prefs(c).edit().putBoolean("widgetUpdating",true).apply()
   val extras=PersistableBundle();extras.putBoolean("manual",true)
   val job=JobInfo.Builder(78,ComponentName(c,RefreshJobService::class.java))
    .setExtras(extras).setOverrideDeadline(0).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build()
   c.getSystemService(JobScheduler::class.java).schedule(job)
  }catch(e:Exception){Store.prefs(c).edit().putBoolean("widgetUpdating",false).apply()}
 }
}
class RefreshJobService:JobService(){
 override fun onStartJob(params:JobParameters?):Boolean{
  thread{
   try{
    val cal=Calendar.getInstance();val day=cal.get(Calendar.DAY_OF_WEEK);val mins=cal.get(Calendar.HOUR_OF_DAY)*60+cal.get(Calendar.MINUTE)
    val manual=params?.extras?.getBoolean("manual",false)?:false
    val marketTime=day in Calendar.MONDAY..Calendar.FRIDAY&&mins in 9*60..17*60+50
    if(manual||marketTime){
     if(manual){val mm=AppWidgetManager.getInstance(this);mm.getAppWidgetIds(ComponentName(this,FinanzaWidget::class.java)).forEach{id->mm.updateAppWidget(id,FinanzaWidget().build(this,Store.load(this)))}}
     currentPeriod=period(this);val items=Store.load(this);items.forEach{fetchItem(it)};val latest=Store.load(this).map{x->items.find{it.symbol==x.symbol}?:x};Store.save(this,latest);Fresh.mark(this,latest)
    }
    val m=AppWidgetManager.getInstance(this);m.getAppWidgetIds(ComponentName(this,FinanzaWidget::class.java)).forEach{id->m.updateAppWidget(id,FinanzaWidget().build(this,Store.load(this)))}
   }catch(e:Exception){}
   Store.prefs(this).edit().putBoolean("widgetUpdating",false).apply()
   try{val m=AppWidgetManager.getInstance(this);m.getAppWidgetIds(ComponentName(this,FinanzaWidget::class.java)).forEach{id->m.updateAppWidget(id,FinanzaWidget().build(this,Store.load(this)))}}catch(e:Exception){}
   jobFinished(params,false)
  }
  return true
 }
 override fun onStopJob(params:JobParameters?)=true
}
class FinanzaWidget:AppWidgetProvider(){
 override fun onUpdate(c:Context,m:AppWidgetManager,ids:IntArray){RefreshScheduler.schedule(c);try{val cached=Store.load(c);ids.forEach{id->m.updateAppWidget(id,build(c,cached))}}catch(e:Exception){}}
 override fun onReceive(c:Context,i:Intent){super.onReceive(c,i)
  if(i.action=="app.bixifinanza.PERIOD"){Store.prefs(c).edit().putString("period",i.getStringExtra("p")?:"1G").apply()}
  if(i.action=="app.bixifinanza.REFRESH"||i.action=="app.bixifinanza.PERIOD"){
   val m=AppWidgetManager.getInstance(c);try{val cached=Store.load(c);m.getAppWidgetIds(ComponentName(c,FinanzaWidget::class.java)).forEach{id->m.updateAppWidget(id,build(c,cached))}}catch(e:Exception){}
   RefreshScheduler.manual(c)
  }}
 fun build(c:Context,items:List<Item>):RemoteViews{
  val rv=RemoteViews(c.packageName,R.layout.widget);rv.removeAllViews(R.id.rows)
  // Tocco ovunque fuori dai periodi apre l'app; i periodi hanno il loro PendingIntent e vincono
  val openApp=PendingIntent.getActivity(c,0,Intent(c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  rv.setOnClickPendingIntent(R.id.root,openApp);rv.setOnClickPendingIntent(R.id.eur,openApp);rv.setOnClickPendingIntent(R.id.footer,openApp);rv.setOnClickPendingIntent(R.id.rows,openApp)
  val refreshPi=PendingIntent.getBroadcast(c,99,Intent(c,FinanzaWidget::class.java).setAction("app.bixifinanza.REFRESH").setData(android.net.Uri.parse("bixi://refresh")),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  rv.setOnClickPendingIntent(R.id.refresh,refreshPi)
  val quoteTime=items.map{it.time}.maxOrNull()?:0
  val sourceError=items.isNotEmpty()&&items.any{it.error.isNotBlank()||it.price.isNaN()}
  val intervalMins=RefreshScheduler.minutes(c);val maxAge=when{intervalMins<=0->12L*60*60*1000;intervalMins>=60->75L*60*1000;else->Fresh.MAX_AGE_MS}
  val fresh=!sourceError&&quoteTime>0&&System.currentTimeMillis()-quoteTime<=maxAge
  rv.setImageViewResource(R.id.dot,if(fresh)R.drawable.dot else R.drawable.dot_red)
  val theme=Store.prefs(c).getString("theme","Vetro")
  val noBg=theme=="Senza sfondo"
  rv.setInt(R.id.root,"setBackgroundResource",when(theme){"Scuro OLED"->R.drawable.widget_bg_oled;"Senza sfondo"->R.drawable.widget_bg_clear;else->R.drawable.widget_bg})
  rv.setInt(R.id.seg,"setBackgroundResource",if(noBg)R.drawable.pill_clear else R.drawable.seg_bg)
  rv.setInt(R.id.eur,"setBackgroundResource",if(noBg)R.drawable.pill_clear else R.drawable.pill_dark)
  val per=period(c)
  listOf("1G" to R.id.p1g,"1S" to R.id.p1s,"1M" to R.id.p1m,"1A" to R.id.p1a).forEach{(label,id)->
   rv.setInt(id,"setBackgroundResource",if(label==per&&!noBg)R.drawable.pill_selected else R.drawable.pill_clear)
   rv.setTextColor(id,if(label==per)Color.WHITE else Color.parseColor("#A9B8CA"))
   val pi=PendingIntent.getBroadcast(c,label.hashCode(),Intent(c,FinanzaWidget::class.java).setAction("app.bixifinanza.PERIOD").putExtra("p",label).setData(android.net.Uri.parse("bixi://period/$label")),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
   rv.setOnClickPendingIntent(id,pi)
  }
  items.take(6).forEachIndexed{idx,it->
   val row=RemoteViews(c.packageName,R.layout.widget_row)
   row.setTextViewText(R.id.ticker,tickerOf(it));row.setTextViewText(R.id.badge,badgeOf(it));row.setTextViewText(R.id.sub,subOf(it))
   row.setTextViewText(R.id.price,fmtPrice(it));row.setTextViewText(R.id.change,fmtChange(it))
   val up=changePct(it)>=0;val stale=it.error.isNotBlank()
   row.setTextColor(R.id.price,if(stale)Color.parseColor("#9AA7B8")else Color.WHITE)
   row.setTextColor(R.id.change,if(stale)Color.parseColor("#9AA7B8")else if(up)Color.parseColor("#3FE0A0")else Color.parseColor("#FF7A90"))
   row.setInt(R.id.change,"setBackgroundResource",if(noBg)R.drawable.pill_clear else if(up)R.drawable.pill_up else R.drawable.pill_down)
   row.setInt(R.id.badge,"setBackgroundResource",if(noBg)R.drawable.pill_clear else R.drawable.pill_dark)
   row.setViewVisibility(R.id.divider,if(idx==0||noBg)View.GONE else View.VISIBLE)
   row.setOnClickPendingIntent(R.id.row_root,openApp);row.setOnClickPendingIntent(R.id.ticker,openApp);row.setOnClickPendingIntent(R.id.price,openApp);rv.addView(R.id.rows,row)
  }
  val dateText=if(quoteTime>0)SimpleDateFormat("d MMM yyyy HH:mm",Locale.ITALY).format(Date(quoteTime)) else ""
  rv.setTextViewText(R.id.footer,when{Store.prefs(c).getBoolean("widgetUpdating",false)->"Aggiornamento…";quoteTime<=0->"Nessuna quotazione";sourceError->"Fonte non raggiungibile · ultima quotazione "+dateText;fresh->"Aggiornato · "+dateText;else->"Ultima quotazione · "+dateText})
  rv.setTextColor(R.id.footer,Color.parseColor("#A9B8CA"))
  return rv
 }
}

class MainActivity:Activity(){
 var items=mutableListOf<Item>();var updating=false
 fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
 override fun onCreate(b:Bundle?){super.onCreate(b);items=Store.load(this);RefreshScheduler.schedule(this);render();refreshAll()}
 fun rounded(color:Int,radius:Int,stroke:Int=0):GradientDrawable{val g=GradientDrawable();g.setColor(color);g.cornerRadius=dp(radius).toFloat();if(stroke!=0)g.setStroke(dp(1),stroke);return g}
 fun tv(s:String,size:Float,bold:Boolean=false,color:Int=Color.WHITE):TextView{val t=TextView(this);t.text=s;t.textSize=size;if(bold)t.typeface=Typeface.create("sans-serif-medium",Typeface.BOLD);t.setTextColor(color);t.includeFontPadding=false;return t}
 fun pill(s:String,bg:Int,fg:Int,size:Float=11f):TextView{val t=tv(s,size,true,fg);t.background=rounded(bg,999);t.setPadding(dp(8),dp(3),dp(8),dp(3));return t}
 fun render(){
  // APP: una pagina senza scorrere, sempre uguale (i temi cambiano solo il widget)
  val root=LinearLayout(this);root.orientation=LinearLayout.VERTICAL;root.setBackgroundColor(Color.parseColor("#0C1A2E"))
  root.setPadding(dp(16),dp(18),dp(16),dp(12))
  col@ run{
  root.addView(tv("Bixi Finanza",26f,true))
  // Selettore periodi, stesso del widget
  val perRow=LinearLayout(this);perRow.orientation=LinearLayout.HORIZONTAL;perRow.gravity=Gravity.CENTER_VERTICAL
  val prlp=LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);prlp.topMargin=dp(10);prlp.bottomMargin=dp(12)
  val eur=pill("EUR",Color.parseColor("#2E435F"),Color.parseColor("#D6E1EE"),12f);eur.setPadding(dp(12),dp(5),dp(12),dp(5));perRow.addView(eur)
  val spacer=View(this);spacer.layoutParams=LinearLayout.LayoutParams(0,dp(1),1f);perRow.addView(spacer)
  val seg=LinearLayout(this);seg.orientation=LinearLayout.HORIZONTAL;seg.background=rounded(Color.parseColor("#101F33"),999,Color.parseColor("#2A405C"));seg.setPadding(dp(3),dp(3),dp(3),dp(3))
  val per=period(this)
  listOf("1G","1S","1M","1A").forEach{label->
   val b=tv(label,12f,true,if(label==per)Color.WHITE else Color.parseColor("#A9B8CA"));b.gravity=Gravity.CENTER;b.minWidth=dp(42);b.setPadding(0,dp(5),0,dp(5))
   if(label==per)b.background=rounded(Color.parseColor("#3A5170"),999)
   b.setOnClickListener{if(period(this)!=label){Store.prefs(this).edit().putString("period",label).apply();render();refreshAll()}}
   seg.addView(b)
  }
  perRow.addView(seg);root.addView(perRow,prlp)
  items.forEachIndexed{idx,it->
   val card=LinearLayout(this);card.orientation=LinearLayout.VERTICAL
   val grad=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(Color.parseColor("#1C3049"),Color.parseColor("#16283F")));grad.cornerRadius=dp(18).toFloat();grad.setStroke(dp(1),Color.parseColor("#2A405C"));card.background=grad
   card.setPadding(dp(14),dp(11),dp(14),dp(10))
   val clp=LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);clp.bottomMargin=dp(10);root.addView(card,clp)
   val row=LinearLayout(this);row.orientation=LinearLayout.HORIZONTAL;row.gravity=Gravity.TOP
   val left=LinearLayout(this);left.orientation=LinearLayout.VERTICAL;left.layoutParams=LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f)
   val nameTv=tv(it.name.ifBlank{tickerOf(it)},17f,true);nameTv.setPadding(0,0,dp(8),0);left.addView(nameTv)
   val meta=if(it.source=="MOT") it.symbol+" · MOT · EUR" else it.symbol+" · "+it.market.ifBlank{"Milan"}+" · "+it.currency
   val metaPill=pill(meta,Color.parseColor("#2E435F"),Color.parseColor("#C7D3E2"),11f);metaPill.isSingleLine=true
   val mlp=LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);mlp.topMargin=dp(6);left.addView(metaPill,mlp)
   if(it.error.isNotBlank()&&it.price.isNaN()){val e=tv(it.error,11f,false,Color.parseColor("#FF7A90"));e.setPadding(0,dp(5),dp(8),0);left.addView(e)}
   row.addView(left)
   val right=LinearLayout(this);right.orientation=LinearLayout.VERTICAL;right.gravity=Gravity.END;right.layoutParams=LinearLayout.LayoutParams(dp(106),ViewGroup.LayoutParams.WRAP_CONTENT)
   val stale=it.error.isNotBlank()
   val priceTv=tv(fmtPrice(it),20f,true,if(stale)Color.parseColor("#9AA7B8")else Color.WHITE);priceTv.isSingleLine=true;priceTv.ellipsize=null;priceTv.gravity=Gravity.END
   right.addView(priceTv,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT))
   val up=changePct(it)>=0
   val ch=pill((if(up)"▲ " else "▼ ")+fmtChange(it),if(up)Color.parseColor("#173E33") else Color.parseColor("#43222E"),if(stale)Color.parseColor("#9AA7B8")else if(up)Color.parseColor("#3FE0A0")else Color.parseColor("#FF7A90"),12f)
   ch.isSingleLine=true;ch.setPadding(dp(10),dp(3),dp(10),dp(3))
   val chlp=LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);chlp.topMargin=dp(5);right.addView(ch,chlp)
   row.addView(right);card.addView(row)
   val remove=pill("🗑  RIMUOVI",Color.parseColor("#22354E"),Color.parseColor("#D6E1EE"),11f);remove.setPadding(dp(12),dp(5),dp(12),dp(5))
   remove.setOnClickListener{items.removeAt(idx);Store.save(this,items);render();updateWidget()}
   val rlp=LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);rlp.gravity=Gravity.END;rlp.topMargin=dp(8);card.addView(remove,rlp)
  }
  // Aggiungi + Aggiorna affiancati
  val btnRow=LinearLayout(this);btnRow.orientation=LinearLayout.HORIZONTAL
  fun halfButton(label:String,filled:Boolean,fn:()->Unit){
   val b=tv(label,14f,true,if(filled)Color.parseColor("#0C1A2E") else Color.parseColor("#D6E1EE"));b.gravity=Gravity.CENTER;b.isSingleLine=true
   b.background=rounded(if(filled)Color.parseColor("#8FB8D8") else Color.parseColor("#16283F"),999,if(filled)0 else Color.parseColor("#2A405C"))
   b.setPadding(0,dp(12),0,dp(12));b.isClickable=true
   b.setOnTouchListener{_,e->when(e.action){MotionEvent.ACTION_DOWN->{b.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.75f).setDuration(80).start()};MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{b.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(120).start()}};false}
   b.setOnClickListener{fn()}
   val lp=LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f);if(btnRow.childCount>0)lp.leftMargin=dp(10);btnRow.addView(b,lp)
  }
  halfButton("+  AGGIUNGI TITOLO",true){addDialog()}
  halfButton(if(updating)"↻  AGGIORNAMENTO…" else "↻  AGGIORNA",updating){if(!updating)refreshAll()}
  val brlp=LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);brlp.topMargin=dp(2);root.addView(btnRow,brlp)
  // Tema: solo widget
  val themeName=Store.prefs(this).getString("theme","Vetro")?:"Vetro"
  val themeBtn=tv("🎨  TEMA WIDGET: "+(if(themeName=="Compatto")"Vetro" else themeName).uppercase(),13f,true,Color.parseColor("#D6E1EE"));themeBtn.gravity=Gravity.CENTER
  themeBtn.background=rounded(Color.parseColor("#2E435F"),12);themeBtn.setPadding(0,dp(11),0,dp(11))
  themeBtn.setOnClickListener{
   val themes=arrayOf("Vetro","Scuro OLED","Senza sfondo");AlertDialog.Builder(this).setTitle("Tema widget").setItems(themes){_,i->Store.prefs(this).edit().putString("theme",themes[i]).apply();render();updateWidget()}.show()
  }
  val optRow=LinearLayout(this);optRow.orientation=LinearLayout.HORIZONTAL
  themeBtn.textSize=12f;optRow.addView(themeBtn,LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f))
  val mins=RefreshScheduler.minutes(this)
  val intBtn=tv("⏱  AGGIORNA: "+(if(mins<=0)"MANUALE" else mins.toString()+" MIN"),12f,true,Color.parseColor("#D6E1EE"));intBtn.gravity=Gravity.CENTER
  intBtn.background=rounded(Color.parseColor("#2E435F"),12);intBtn.setPadding(0,dp(11),0,dp(11))
  intBtn.setOnClickListener{
   val labels=arrayOf("15 minuti","30 minuti","60 minuti","Solo manuale");val values=arrayOf(15,30,60,0)
   AlertDialog.Builder(this).setTitle("Aggiornamento automatico").setItems(labels){_,i->Store.prefs(this).edit().putInt("refreshMinutes",values[i]).apply();RefreshScheduler.schedule(this);render()}.show()
  }
  val ilp=LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f);ilp.leftMargin=dp(10);optRow.addView(intBtn,ilp)
  val tblp=LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.WRAP_CONTENT);tblp.topMargin=dp(10);root.addView(optRow,tblp)
  val t=items.map{it.time}.maxOrNull()?:0
  val foot=tv(if(t>0)"Ultimo aggiornamento: "+SimpleDateFormat("d MMM yyyy HH:mm",Locale.ITALY).format(Date(t)) else "",11f,false,Color.parseColor("#7286A0"))
  foot.gravity=Gravity.CENTER;foot.setPadding(0,dp(12),0,0);root.addView(foot)
  }
  setContentView(root)
 }
 fun addDialog(){
  val box=LinearLayout(this);box.orientation=LinearLayout.VERTICAL
  val sym=EditText(this);sym.hint="ISIN o ticker";val name=EditText(this);name.hint="Nome, facoltativo";val src=Spinner(this);src.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,arrayOf("YAHOO azioni/ETF","MOT BTP Borsa Italiana"));box.addView(sym);box.addView(name);box.addView(src)
  AlertDialog.Builder(this).setTitle("Aggiungi titolo").setView(box).setPositiveButton("Verifica e aggiungi"){_,_->
   val item=Item(sym.text.toString().trim().uppercase(),name.text.toString().trim(),source=if(src.selectedItemPosition==1)"MOT" else "YAHOO")
   currentPeriod=period(this);thread{fetchItem(item);runOnUiThread{
    if(item.error.isNotBlank()&&item.price.isNaN()){Toast.makeText(this,"Non trovato: ${item.error}",Toast.LENGTH_LONG).show()}
    else{items.add(item);Store.save(this,items);render();updateWidget();Toast.makeText(this,"${item.name} · ${item.market} · ${item.currency}",Toast.LENGTH_LONG).show()}
   }}
  }.setNegativeButton("Annulla",null).show()
 }
 fun refreshAll(){if(updating)return;updating=true;Handler(Looper.getMainLooper()).postDelayed({if(updating)render()},180);currentPeriod=period(this);val snapshot=items.toList();thread{snapshot.forEach{fetchItem(it)};Fresh.mark(this,snapshot);runOnUiThread{updating=false;Store.save(this,items);render();updateWidget()}}}
 fun updateWidget(){val m=AppWidgetManager.getInstance(this);val w=FinanzaWidget();m.getAppWidgetIds(ComponentName(this,FinanzaWidget::class.java)).forEach{id->m.updateAppWidget(id,w.build(this,items))}}
}
