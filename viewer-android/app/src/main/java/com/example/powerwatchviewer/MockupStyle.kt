package com.example.powerwatchviewer

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.time.Instant


fun Modifier.dashedOutline(color: Color,radius: Dp=12.dp): Modifier=drawBehind {
    drawRoundRect(color,cornerRadius=CornerRadius(radius.toPx()),style=Stroke(1.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(),4.dp.toPx()))))
}

internal fun DrawScope.paintHatch(color: Color,left: Float,top: Float,width: Float,height: Float) {
    if(width<=0||height<=0)return
    drawRect(color.copy(alpha=.13f),Offset(left,top),Size(width,height))
    clipRect(left,top,left+width,top+height) {
        var x=left-height
        while(x<left+width){drawLine(color.copy(alpha=.58f),Offset(x,top+height),Offset(x+height,top),3.dp.toPx());x+=8.dp.toPx()}
    }
}

@Composable fun PlannedProgress(progress: Float,color: Color,label: String) {
    Canvas(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).semantics {
        contentDescription=label
        progressBarRangeInfo=ProgressBarRangeInfo(progress,0f..1f)
    }) {
        drawRect(color.copy(alpha=.12f))
        paintHatch(color,0f,0f,size.width*progress,size.height)
    }
}

/** The visual control follows the 34 dp mock; its touch target remains 48 dp. */
@Composable fun CompactIconButton(icon: ImageVector,label: String,onClick: ()->Unit,enabled: Boolean=true) {
    IconButton(onClick=onClick,enabled=enabled,modifier=Modifier.size(48.dp)) {
        Box(Modifier.size(34.dp).background(SurfaceColor,RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center) {
            Icon(icon,label,Modifier.size(18.dp),tint=if(enabled)Muted else Muted.copy(alpha=.4f))
        }
    }
}

@Composable fun EnergySymbol(state: String,size: Dp=20.dp,description: String?=null) {
    val outage = PowerOff
    if(state!="POWER_OFF")Icon(if(state=="POWER_ON")Icons.Default.Bolt else Icons.Default.HelpOutline,description,tint=powerColor(state),modifier=Modifier.size(size))
    else Canvas(Modifier.size(size).then(if(description==null)Modifier else Modifier.semantics {contentDescription=description})) {
        val unit=this.size.width/24f
        val bolt=Path().apply {moveTo(13f*unit,2f*unit);lineTo(3f*unit,14f*unit);lineTo(10f*unit,14f*unit);lineTo(9f*unit,22f*unit);lineTo(19f*unit,10f*unit);lineTo(12f*unit,10f*unit);close()}
        drawPath(bolt,outage,style=Stroke(1.7f*unit,cap=StrokeCap.Round,join=StrokeJoin.Round))
        drawLine(outage,Offset(3f*unit,21f*unit),Offset(21f*unit,3f*unit),2f*unit,cap=StrokeCap.Round)
    }
}

@Composable fun EnergyChip(state: String,planned: Boolean=false) {
    val color=powerColor(state)
    Box(Modifier.size(28.dp).then(if(planned)Modifier.dashedOutline(color.copy(alpha=.65f),8.dp) else Modifier.background(color.copy(alpha=.13f),RoundedCornerShape(8.dp))),contentAlignment=Alignment.Center){EnergySymbol(state,15.dp)}
}

@Composable fun CompactFilter(selected: Boolean,label: String,onClick: ()->Unit) {
    FilterChip(selected,onClick,label={Text(label,style=MaterialTheme.typography.labelLarge)},shape=RoundedCornerShape(20.dp),
        border=if(selected)BorderStroke(1.dp,Hairline) else null,
        colors=FilterChipDefaults.filterChipColors(containerColor=SurfaceColor,labelColor=Muted,selectedContainerColor=ChartSurface,selectedLabelColor=MaterialTheme.colorScheme.onSurface))
}

@Composable fun SmallHeading(text: String,modifier: Modifier=Modifier) {
    Text(text,modifier,style=MaterialTheme.typography.labelLarge.copy(letterSpacing=.55.sp),fontWeight=FontWeight.Bold,color=Muted)
}

@Composable fun CompactNavigation(tab: String,onSelect: (String)->Unit) {
    Column(Modifier.background(Ink)) {
        HorizontalDivider(color=ChartSurface)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=10.dp,vertical=7.dp)) {
            listOf(Triple("today","Зараз",Icons.Default.Bolt),Triple("changes","Зміни",Icons.Default.TrendingUp),Triple("history","Аналітика",Icons.Default.BarChart)).forEach {(key,label,icon)->
                val selected=tab==key
                Column(Modifier.weight(1f).heightIn(min=56.dp).clip(RoundedCornerShape(12.dp)).selectable(selected,onClick={onSelect(key)},role=Role.Tab).padding(vertical=3.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Box(Modifier.size(48.dp,28.dp).background(if(selected)ChartSurface else Color.Transparent,RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){Icon(icon,null,Modifier.size(19.dp),tint=if(selected)MaterialTheme.colorScheme.onSurface else Muted)}
                    Text(label,style=MaterialTheme.typography.labelMedium,color=if(selected)MaterialTheme.colorScheme.onSurface else Muted,maxLines=1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun HomeTimeline(day: JSONObject,now: Long,onDay: ()->Unit,checkedAt: String?=null,saved: Boolean=false) {
    val view=graphicDay(day);val from=timestamp(view.optString("start"))!!;val to=timestamp(view.optString("end"))!!
    val pieces=homeTimeline(view,now);val measurer=rememberTextMeasurer();val density=LocalDensity.current
    val colors = powerColors()
    val unknown = NoData
    val marker = MaterialTheme.colorScheme.onSurface
    val style=MaterialTheme.typography.labelSmall.copy(fontSize=10.5.sp,color=Muted)
    Column(Modifier.fillMaxWidth().padding(top=4.dp,bottom=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val checked=checkedAt?.takeIf {timestamp(it)!=null}?.let {
                (if(saved)"Збережений графік · " else "Перевірено з джерелом · ")+friendlyTime(it,now).replace("Сьогодні · ","")
            }
            if(checked!=null&&maxWidth.value/density.fontScale<335)Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
                SmallHeading("ФАКТ І ГРАФІК")
                Text(checked,style=MaterialTheme.typography.labelSmall,color=Quiet)
            } else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                SmallHeading("ФАКТ І ГРАФІК",Modifier.weight(1f))
                checked?.let {Text(it,style=MaterialTheme.typography.labelSmall,color=Quiet)}
            }
        }
        Canvas(Modifier.fillMaxWidth().height(78.dp).clickable(onClickLabel="Відкрити день",onClick=onDay).semantics {
            contentDescription="Сьогодні на шкалі часу: "+pieces.joinToString("; "){"${if(it.planned)"План" else "Спостереження"}: ${powerLabel(it.state)}, ${intervalClock(Instant.ofEpochMilli(it.start).toString(),view.getString("date_local"))}–${intervalClock(Instant.ofEpochMilli(it.end).toString(),view.getString("date_local"))}"}
        }) {
            val y=23.dp.toPx();val h=26.dp.toPx()
            val clip=Path().apply {addRoundRect(androidx.compose.ui.geometry.RoundRect(0f,y,size.width,y+h,CornerRadius(6.dp.toPx())))}
            clipPath(clip) {
                drawRect(unknown.copy(alpha=.2f),Offset(0f,y),Size(size.width,h))
                pieces.forEach {p->val x=chartFraction(p.start,from,to)*size.width;val width=(chartFraction(p.end,from,to)*size.width-x)
                    if(p.planned)paintHatch(colors.getOrElse(p.state) { colors.getValue("UNKNOWN") },x,y,width,h)
                    else drawRect(if(p.state=="UNKNOWN")unknown.copy(alpha=.35f) else colors.getOrElse(p.state) { colors.getValue("UNKNOWN") },Offset(x,y),Size(width,h))
                }
            }
            if(now in from..to) {
                val x=chartFraction(now,from,to)*size.width
                drawLine(marker,Offset(x,y-4.dp.toPx()),Offset(x,y+h+4.dp.toPx()),2.dp.toPx())
                val text=measurer.measure("зараз",style.copy(color=marker,fontWeight=FontWeight.Bold))
                drawText(text,topLeft=Offset((x-text.size.width/2f).coerceIn(0f,(size.width-text.size.width).coerceAtLeast(0f)),0f))
            }
            val ticks=timelineTicks(from,to,size.width/density.density,density.fontScale)
            val labels=placeAxisLabels(ticks,from,to,size.width){measurer.measure(it,style).size.width.toFloat()}
            labels.forEach {label->drawText(measurer.measure(label.text,style),topLeft=Offset(label.x,y+h+9.dp.toPx()))}
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(16.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            TimelineKindKey(false,"факт");TimelineKindKey(true,"графік")
            TimelineKindKey(false,"без даних",NoData.copy(alpha=.55f))
        }
    }
}

@Composable fun TimelineKindKey(planned: Boolean,label: String,color: Color=Color.Unspecified) {
    val swatch = if(color == Color.Unspecified) Muted else color
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.size(16.dp,9.dp).clip(RoundedCornerShape(3.dp))){if(planned)paintHatch(swatch,0f,0f,size.width,size.height) else drawRect(swatch)}
        Text(label,color=Muted,style=MaterialTheme.typography.labelSmall)
    }
}
