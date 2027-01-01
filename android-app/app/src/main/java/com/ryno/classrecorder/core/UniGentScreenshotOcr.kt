package com.ryno.classrecorder.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.icu.text.Transliterator
import java.nio.charset.Charset
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/** Fully local. Full-page text determines grid anchors only; content never crosses card boundaries. */
internal object UniGentScreenshotOcr {
    suspend fun scan(context: Context, uri: Uri): ScreenshotTimetableScan {
        val bitmap = withContext(Dispatchers.IO) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                require(w > 0 && h > 0) { "The screenshot could not be opened" }
                val scale = min(1.0, min(4096.0 / maxOf(w, h), sqrt(10_000_000.0 / (w.toDouble()*h))))
                decoder.setTargetSize((w*scale).roundToInt().coerceAtLeast(1),(h*scale).roundToInt().coerceAtLeast(1))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        try {
            return withContext(Dispatchers.Default) {
                data class Anchors(val lines:List<TimetableTextBox>,val tokens:List<TimetableTextBox>,
                                   val symbols:List<TimetableTextBox>)
                suspend fun anchors(source:Bitmap):Anchors {
                    val sx=bitmap.width.toDouble()/source.width
                    val sy=bitmap.height.toDouble()/source.height
                    fun box(text:String,r:Rect)=TimetableTextBox(text,(r.left*sx).roundToInt(),
                        (r.top*sy).roundToInt(),(r.right*sx).roundToInt(),(r.bottom*sy).roundToInt())
                    val lines=recognize(recognizer,source).textBlocks.flatMap{it.lines}
                    val elements=lines.flatMap{it.elements}
                    return Anchors(lines.mapNotNull{a->a.boundingBox?.let{box(a.text,it)}},
                        elements.mapNotNull{a->a.boundingBox?.let{box(a.text,it)}},
                        elements.flatMap{it.symbols}.mapNotNull{a->a.boundingBox?.let{box(a.text,it)}})
                }
                fun detect(a:Anchors)=UniGentGridParser.detectGeometry(bitmap.width,bitmap.height,
                    a.lines,a.tokens,a.symbols,bitmap::getPixel)
                val first=anchors(bitmap)
                var geometry=detect(first)
                // Reduced JPEGs sometimes make only the weekday/hour labels too small
                // for the model. Retry with scaled real pixels, never invented labels.
                if(geometry.cards.isEmpty() && geometry.issue?.startsWith("Couldn't reliably locate the weekday")==true) {
                    val scale=minOf(2.0,4096.0/maxOf(bitmap.width,bitmap.height),
                        sqrt(10_000_000.0/(bitmap.width.toDouble()*bitmap.height)))
                    if(scale>=1.20) {
                        coroutineContext.ensureActive()
                        val enlarged=Bitmap.createScaledBitmap(bitmap,
                            (bitmap.width*scale).roundToInt(),(bitmap.height*scale).roundToInt(),true)
                        val second=anchors(enlarged)
                        enlarged.recycle() // task completed; source raster remains untouched
                        val merged=Anchors((first.lines+second.lines).distinct(),
                            (first.tokens+second.tokens).distinct(),(first.symbols+second.symbols).distinct())
                        val retry=detect(merged)
                        if(retry.cards.isNotEmpty())geometry=retry
                        else {
                            val retrySecond=detect(second)
                            if(retrySecond.cards.isNotEmpty())geometry=retrySecond
                        }
                    }
                }
                if (geometry.issue != null && geometry.cards.isEmpty()) {
                    return@withContext ScreenshotTimetableScan(emptyList(),geometry.weekSpecific,geometry.issue)
                }
                // The Chinese model may emit simplified characters for Traditional ink. Only
                // convert characters outside the Traditional Big5 repertoire, preserving valid
                // Taiwanese forms and names already recognized in Traditional script.
                val trad = runCatching { Transliterator.getInstance("Hans-Hant") }.getOrNull()
                val big5 = runCatching { Charset.forName("Big5").newEncoder() }.getOrNull()
                fun traditional(s:String):String =
                    if (trad == null || big5 == null) s else s.map { ch ->
                        if (Character.UnicodeScript.of(ch.code)==Character.UnicodeScript.HAN &&
                            !big5.canEncode(ch)) trad.transliterate(ch.toString()) else ch.toString()
                    }.joinToString("")
                val result = geometry.cards.map { card ->
                    coroutineContext.ensureActive()
                    val prepared = prepare(bitmap,card)
                    if (prepared == null) UniGentCardText.read(card,emptyList()) else {
                        suspend fun readVariant(mode:Int):List<UniGentReading> {
                            val image=prepared.render(mode)
                            val text=recognize(recognizer,image)
                            val rows=prepared.read(text,mode).map { it.copy(text=traditional(it.text)) }
                            image.recycle() // ML task completed; no concurrent crop uses this bitmap
                            return rows
                        }
                        // Three independent appearances of the very same pixels: no neighboring
                        // columns, no remote classifier. Preserve source spacing for the color read.
                        val primary=readVariant(0)
                        coroutineContext.ensureActive()
                        val natural=readVariant(1)
                        coroutineContext.ensureActive()
                        val gentle=readVariant(2)
                        val completed=prepared.bands.mapIndexed { index,b ->
                            val choices=listOf(primary[index],natural[index],gentle[index])
                            val selection=UniGentCardText.choose(choices,index==0)
                            val restored=prepared.restoreVisiblePunctuation(selection.text,index)
                            UniGentInkRow(b.sourceTop,b.sourceBottom,restored,b.clipped,selection.uncertain)
                        }
                        UniGentCardText.read(card,completed)
                    }
                }
                ScreenshotTimetableScan(result.sortedWith(compareBy({it.day},{it.start})),geometry.weekSpecific,geometry.issue)
            }
        } finally {
            recognizer.close()
            // Do not recycle the input to an in-flight model task on coroutine cancellation.
        }
    }

    private suspend fun recognize(recognizer: TextRecognizer, bitmap: Bitmap): Text =
        suspendCancellableCoroutine { continuation ->
            recognizer.process(InputImage.fromBitmap(bitmap,0))
                .addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
                .addOnFailureListener { if (continuation.isActive) continuation.resumeWithException(it) }
                .addOnCanceledListener { continuation.cancel() }
        }

    private data class Band(val sourceTop:Int, val sourceBottom:Int, val destTop:Int, val destBottom:Int, val clipped:Boolean)
    private class Prepared(
        val w:Int, val h:Int, val argb:IntArray, val normalized:IntArray, val bg:Int,
        val bands:List<Band>, val outWidth:Int, val outHeight:Int, val leftPad:Int
    ) {
        // 0: strong contrast with isolated lines; 1: source colors and actual line gaps;
        // 2: gentle grayscale, actual gaps, increased glyph size and anti-aliasing.
        private fun factor(mode:Int):Double = minOf((outWidth-leftPad*2).toDouble()/w * (if(mode==2)1.28 else 1.0),
            if(mode==0)Double.MAX_VALUE else 2000.0/(bands.last().sourceBottom-bands.first().sourceTop).coerceAtLeast(1))
        private fun destBand(b:Band,mode:Int):Pair<Int,Int> {
            if(mode==0) return b.destTop to b.destBottom
            val factor=factor(mode)
            return (leftPad+(b.sourceTop-bands.first().sourceTop)*factor).roundToInt() to
                (leftPad+(b.sourceBottom-bands.first().sourceTop)*factor).roundToInt()
        }
        fun render(mode:Int):Bitmap {
            val data=when(mode) {
                1 -> argb.copyOf().also { color ->
                    // The dark card gutter can look like a spurious leading letter
                    // or numeral. Only mask outside the physical ink's horizontal
                    // bounds, preserving actual faint/pale and clipped strokes inside.
                    val pad=maxOf(2,(w*.015).roundToInt())
                    for(b in bands) {
                        val ms=marks(b)
                        if(ms.isEmpty())continue
                        val left=(ms.first().left-pad).coerceAtLeast(0)
                        val right=(ms.last().right+pad).coerceAtMost(w)
                        for(y in b.sourceTop until b.sourceBottom) {
                            for(x in 0 until left)color[y*w+x]=bg
                            for(x in right until w)color[y*w+x]=bg
                        }
                    }
                }
                2 -> IntArray(normalized.size) {
                    val gray=(normalized[it] and 255)
                    val softened=(255.0-224.0*((255-gray)/255.0)).roundToInt()
                    Color.rgb(softened,softened,softened)
                }
                else -> normalized
            }
            val src=Bitmap.createBitmap(data,w,h,Bitmap.Config.ARGB_8888)
            val width=(w*factor(mode)).roundToInt()+leftPad*2
            val height=destBand(bands.last(),mode).second+leftPad
            val dst=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            val canvas=Canvas(dst)
            canvas.drawColor(if(mode==1) bg else Color.WHITE)
            val paint=Paint(Paint.FILTER_BITMAP_FLAG)
            // Preserve genuine white space above and below text; black rounded
            // corners and card edges cannot influence the line classifier.
            for(b in bands) {
                val (top,bottom)=destBand(b,mode)
                canvas.drawBitmap(src,Rect(0,b.sourceTop,w,b.sourceBottom),
                    Rect(leftPad,top,width-leftPad,bottom),paint)
            }
            src.recycle()
            return dst
        }
        private data class Part(val x:Int,val right:Int,val value:String,val confidence:Float)
        private data class Mark(val left:Int,val right:Int,val top:Int,val bottom:Int,val density:Double,
                                val curve:Double) {
            val width get()=right-left
            val height get()=bottom-top
        }
        private fun marks(b:Band):List<Mark> {
            val result=mutableListOf<Mark>()
            fun dark(x:Int,y:Int)=(normalized[y*w+x] and 255)<143
            fun mark(left:Int,right:Int) {
                var top=b.sourceBottom;var bottom=b.sourceTop
                var total=0
                for(y in b.sourceTop until b.sourceBottom) for(x in left until right) if(dark(x,y)) {
                    top=minOf(top,y); bottom=maxOf(bottom,y+1);total++
                }
                if(bottom<=top) return
                fun centroid(a:Int,b0:Int):Double {
                    var sum=0;var n=0
                    for(y in a until b0) for(x in left until right) if(dark(x,y)){sum+=x;n++}
                    return if(n==0)(left+right-1)/2.0 else sum.toDouble()/n
                }
                val height=bottom-top
                val k=maxOf(1,height/4)
                val ends=(centroid(top,top+k)+centroid(bottom-k,bottom))/2
                val middle=centroid(top+height/3,(top+height*2/3).coerceAtLeast(top+height/3+1))
                result+=Mark(left,right,top,bottom,total.toDouble()/((right-left)*height),ends-middle)
            }
            var start=-1
            for(x in 0..w) {
                val occupied=x<w && (b.sourceTop until b.sourceBottom).any{dark(x,it)}
                if(occupied) { if(start<0)start=x }
                else if(start>=0) { mark(start,x);start=-1 }
            }
            return result
        }
        /** Recover only unambiguous source-rendered punctuation. A clipped unknown CJK
         * glyph is never reconstructed. These shape tests also work on synthetic cards. */
        fun restoreVisiblePunctuation(text:String,index:Int):String {
            val b=bands[index]
            val ms=marks(b)
            val h=b.sourceBottom-b.sourceTop
            if(h<6 || ms.isEmpty()) return text
            fun paren(m:Mark):Int {
                if(m.height<h*.85 || m.width>h*.36 || m.width<h*.16 || m.density>.85) return 0
                return if(m.curve>=m.width*.15) 1 else if(m.curve<=-m.width*.15) -1 else 0
            }
            val last3=ms.takeLast(3)
            val dots=last3.size==3 && last3.all {it.height<=h*.47 && it.width<=h*.47 && it.top-b.sourceTop>=h*.48}
            val glyphs=if(dots)ms.dropLast(3) else ms
            val original=UniGentCardText.clean(text)
            val ellipsis=original.endsWith("…") || original.endsWith("...")
            var t=if(dots || ellipsis) original.trimEnd('.', '…','⋯','．') else original
            if(glyphs.isEmpty()) return text
            val last=glyphs.last()
            val tail=glyphs.takeLast(3)
            if(tail.size==3 && paren(tail.first())==1 && paren(tail.last())==-1 &&
                tail[1].width>=h*.73 && tail[1].height<=h*.30 &&
                tail[1].top-b.sourceTop in (h*.20).roundToInt()..(h*.65).roundToInt()) {
                // The complete image has a literal parenthesized horizontal Han stroke.
                t=if(tail.size==glyphs.size) "(一)" else
                    t.replace(Regex("[（(]?[一–—_−-]?[）)]?$"),"")+"(一)"
            } else if(index>0 && tail.size==3 && paren(tail.first())==1 && paren(tail.last())==-1) {
                t=t.replace(Regex("[（(]*([0-9]+)[）)]*$"),"($1)")
            } else if(index==0 && dots && paren(last)==1) {
                if(!t.endsWith("("))t+="("
            } else if(index>0 && h >= (bands.first().sourceBottom-bands.first().sourceTop)*1.08 && !dots) {
                val bars=glyphs.takeLastWhile { it.height>=h*.78 && it.width<=h*.26 && it.density>=.86 }
                // Only append Latin Roman numerals to a recognized Han title fragment.
                // Multiple bars must be contiguous and separated from a substantial glyph.
                if(bars.size in 1..3 && glyphs.size>bars.size &&
                    glyphs[glyphs.size-bars.size-1].width>=h*.65 &&
                    bars.zipWithNext().all{(x,y)->(y.left-x.right)<=h*.32} &&
                    Regex("\\p{IsHan}[IⅠⅡⅢ|l1]*$").containsMatchIn(t)) {
                    t=t.replace(Regex("[IⅠⅡⅢ|l1]+$"),"")+"I".repeat(bars.size)
                }
            }
            return t + if(dots||ellipsis) "…" else ""
        }
        /** Map text to physical ink rows; confidence and glyph coverage help select among reads. */
        fun read(text:Text,mode:Int):List<UniGentReading> {
            val parts=bands.map { mutableListOf<Part>() }
            val positions=bands.map{destBand(it,mode)}
            fun bandAt(y:Int)=positions.indexOfFirst { y in it.first-3..it.second+3 }
            fun add(value:String,r:Rect?,confidence:Float) {
                if(r==null || value.isBlank())return
                val b=bandAt(r.centerY())
                if(b>=0)parts[b].add(Part(r.left,r.right,value,confidence))
            }
            for(line in text.textBlocks.flatMap{it.lines}) {
                val r=line.boundingBox ?: continue
                val one=positions.indexOfFirst { r.top>=it.first-9 && r.bottom<=it.second+9 }
                if(one>=0) parts[one].add(Part(r.left,r.right,line.text,line.confidence))
                else for(e in line.elements) {
                    val box=e.boundingBox ?: continue
                    if(positions.any{box.top>=it.first-9 && box.bottom<=it.second+9} || e.symbols.isEmpty())
                        add(e.text,box,e.confidence)
                    else for(s in e.symbols)add(s.text,s.boundingBox,s.confidence)
                }
            }
            return bands.mapIndexed { i,b ->
                val p=parts[i].sortedBy{it.x}
                val value=p.fold(""){a,v->UniGentCardText.join(a,v.value.trim())}
                val conf=if(p.isEmpty())0.0 else p.sumOf{(it.confidence.coerceIn(0f,1f)*it.value.length).toDouble()}/p.sumOf{it.value.length}.coerceAtLeast(1)
                val ms=marks(b)
                val inkWidth=(ms.lastOrNull()?.right ?: 0)-(ms.firstOrNull()?.left ?: 0)
                val actual=(p.maxOfOrNull{it.right}?:0)-(p.minOfOrNull{it.x}?:0)
                val coverage=if(inkWidth<=0)0.0 else (actual/factor(mode)/inkWidth).coerceIn(0.0,1.0)
                UniGentReading(value,conf,coverage)
            }
        }
    }

    /** Convert white-on-pastel or dark-on-light glyphs to dark text on paper before upscaling.
     * Neutral grayscale thresholding alone erases thin glyphs on pale yellow/pink backgrounds.
     * Separating each real ink row adds breathing space for the recognizer without changing its role.
     */
    private fun prepare(image:Bitmap, card:TimetableCardRegion):Prepared? {
        val l=card.left.coerceIn(0,image.width-1)
        val r=card.right.coerceIn(l+1,image.width)
        val t=card.top.coerceIn(0,image.height-1)
        val b=card.bottom.coerceIn(t+1,image.height)
        val down=min(1.0,min(500.0/(r-l),1500.0/(b-t)))
        val w=((r-l)*down).roundToInt().coerceAtLeast(1)
        val h=((b-t)*down).roundToInt().coerceAtLeast(1)
        if(w<8 || h<8) return null
        val a=IntArray(w*h)
        if(w==r-l && h==b-t) image.getPixels(a,0,w,l,t,w,h) else {
            val thumb=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            Canvas(thumb).drawBitmap(image,Rect(l,t,r,b),Rect(0,0,w,h),Paint(Paint.FILTER_BITMAP_FLAG))
            thumb.getPixels(a,0,w,0,0,w,h)
            thumb.recycle()
        }
        val histogram=IntArray(4096)
        fun bin(c:Int)=((c ushr 12) and 0xf00) or ((c ushr 8) and 0xf0) or ((c ushr 4) and 0xf)
        for(y in h/8 until maxOf(h/8+1,h-h/8) step 2)
            for(x in w/6 until maxOf(w/6+1,w-w/6) step 2) histogram[bin(a[y*w+x])]++
        val mode=histogram.indices.maxByOrNull { histogram[it] } ?: return null
        val rgb=IntArray(3)
        var count=0
        for(i in a.indices step 3) {
            val c=a[i]
            if(bin(c)!=mode) continue
            rgb[0]+=Color.red(c); rgb[1]+=Color.green(c); rgb[2]+=Color.blue(c); count++
        }
        if(count==0) return null
        for(i in rgb.indices) rgb[i]/=count
        val bg=Color.rgb(rgb[0],rgb[1],rgb[2])
        val light=IntArray(3){255-rgb[it]}
        val dark=IntArray(3){-rgb[it]}
        fun norm(v:IntArray)=v.sumOf { it*it }.coerceAtLeast(1)
        val wl=norm(light)
        val wd=norm(dark)
        fun projection(c:Int,v:IntArray):Int = (Color.red(c)-rgb[0])*v[0]+(Color.green(c)-rgb[1])*v[1]+(Color.blue(c)-rgb[2])*v[2]
        var lighter=0; var darker=0
        for (y in maxOf(2,w/25) until minOf(h-h/12,w*2) step 2)
            for(x in maxOf(2,w/16) until w-w/12 step 2) {
                val c=a[y*w+x]
                if(projection(c,light)>.55*wl) lighter++
                if(projection(c,dark)>.55*wd) darker++
            }
        val ink=if(lighter>=darker) light else dark
        val scale=255.0/(norm(ink)*.92)
        val normalized=IntArray(a.size)
        val useRow=BooleanArray(h)
        val inkWidth=IntArray(h)
        val margin=maxOf(1,(w*.018).roundToInt())
        val radius=minOf((w*.085).roundToInt(),h/5)
        for(y in 0 until h) {
            var inkCount=0
            val dy=minOf(y,h-1-y)
            // Ignore rounded-corner outside pixels (important on light theme).
            val corner=if (dy<radius && radius>0) {
                (radius-sqrt((radius*radius - (radius-dy)*(radius-dy)).coerceAtLeast(0).toDouble())).roundToInt()
            } else 0
            val edge=maxOf(margin,corner+margin)
            for(x in 0 until w) {
                val index=y*w+x
                val amount=if (x<edge || x>=w-edge || y<margin/2 || y>=h-margin/2) 0
                    else ((projection(a[index],ink)*scale)-7).roundToInt().coerceIn(0,255)
                if(amount>92) inkCount++
                val gray=255-amount
                normalized[index]=Color.rgb(gray,gray,gray)
            }
            inkWidth[y]=inkCount
            useRow[y]=inkCount>=maxOf(2,(w*.011).roundToInt())
        }
        val spans=mutableListOf<Pair<Int,Int>>()
        var start=-1; var last=-1
        val bridge=maxOf(1,(w*.009).roundToInt())
        for(y in 0..h) {
            if (y<h && useRow[y]) {
                if(start<0) start=y
                last=y
            } else if(start>=0 && (y==h || y-last>bridge)) {
                if(last-start+1 >= maxOf(3,(w*.022).roundToInt())) spans+=start to last+1
                start=-1
            }
        }
        if(spans.isEmpty()) return null
        // Limit transient memory and prevent malformed screenshots from producing unbounded row work.
        // A Latin descender may bridge two otherwise separate CJK lines. Look for a
        // low-density valley at a plausible baseline; never split an ordinary one-line span.
        val reference=(spans.first().second-spans.first().first).coerceAtLeast(4)
        val refined=mutableListOf<Pair<Int,Int>>()
        for ((top,bottom) in spans) {
            var a0=top
            while (bottom-a0 > reference*1.68 && refined.size<24) {
                val peak=(a0 until bottom).maxOf { inkWidth[it] }
                val threshold=minOf(w*.075,peak*.16).roundToInt().coerceAtLeast(2)
                val first=(a0+reference*.88).roundToInt()
                val end=minOf((a0+reference*1.86).roundToInt(),bottom-maxOf(4,(reference*.27).roundToInt()))
                var cut=-1
                var valley=0
                for (y in first until end) {
                    if (inkWidth[y]<=threshold) {
                        valley++
                        if(valley>=maxOf(2,(reference*.15).roundToInt())) cut=y+1
                    } else if(cut>=0) break else valley=0
                }
                if(cut<=a0 || cut>=bottom) break
                refined+=a0 to cut; a0=cut
            }
            refined+=a0 to bottom
        }
        val selected=refined.take(24)
        // Renderer ellipses sit at the right of the field as three aligned low dots.
        // Their position is independent of whether the OCR emits zero, one, or three dots.
        fun visuallyEllipsized(top:Int,bottom:Int):Boolean {
            val rh=bottom-top
            if(rh<5) return false
            data class Mark(val left:Int,val width:Int,val top:Int,val height:Int)
            val marks=ArrayList<Mark>()
            var from=-1; var minY=rh; var maxY=-1
            for(x in 0..w) {
                var hasPixel=false
                if(x<w) for(y in top until bottom) {
                    if((normalized[y*w+x] and 255) < 143) {
                        hasPixel=true; minY=minOf(minY,y-top); maxY=maxOf(maxY,y-top)
                    }
                }
                if(hasPixel) { if(from<0) from=x }
                else if(from>=0) { marks+=Mark(from,x-from,minY,maxY-minY+1); from=-1; minY=rh; maxY=-1 }
            }
            val end=marks.takeLast(3)
            return end.size==3 && end.last().left>.70*w && end.last().left-end.first().left<1.5*rh &&
                end.all { it.height<=.47*rh && it.width<=.47*rh && it.top>=.48*rh }
        }
        val heights=selected.map { it.second-it.first }.sorted()
        val factor=minOf(4.0,45.0/heights[heights.size/2],
            960.0/w,1350.0/selected.sumOf{it.second-it.first}.coerceAtLeast(1)).coerceAtLeast(.3)
        val pad=14
        var dest=pad
        val bands=selected.map { (a0,b0) ->
            val bottom=dest+((b0-a0)*factor).roundToInt().coerceAtLeast(1)
            Band(a0,b0,dest,bottom,b0>=h-maxOf(margin*2,(w*.032).roundToInt()) || visuallyEllipsized(a0,b0)).also { dest=bottom+18 }
        }
        return Prepared(w,h,a,normalized,bg,bands,(w*factor).roundToInt()+pad*2,dest+pad,pad)
    }
}
