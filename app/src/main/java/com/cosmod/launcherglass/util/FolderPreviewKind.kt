package com.cosmod.launcherglass.util

import android.graphics.Path
import android.graphics.RectF
import com.cosmod.launcherglass.ui.onextbox.addOplusSmoothRoundRect

internal enum class FolderPreviewKind(val previewWidth:Int,val previewHeight:Int,val corner:Float) {
    // Stock ColorOS 17 plate proportions, scaled to the measured folder bounds.
    STANDARD(195,195,47f),
    STRETCHED(456,195,47f),
    LARGE(456,465,70f);

    fun cornerRadius(width:Float,height:Float)=
        corner*minOf(width,height).coerceAtLeast(0f)/minOf(previewWidth,previewHeight)

    fun setOutline(path:Path,bounds:RectF,radius:Float=cornerRadius(bounds.width(),bounds.height())){
        path.rewind()
        if(!addOplusSmoothRoundRect(path,bounds,radius,3f) || path.isEmpty){
            path.rewind()
            path.addRoundRect(bounds,radius,radius,Path.Direction.CW)
        }
    }

    companion object {
        fun classify(name:String,spanX:Int,spanY:Int):FolderPreviewKind? {
            if(!name.contains("FolderIcon"))return null
            return when {
                spanX!=spanY->STRETCHED
                name.contains("BigFolder") || spanX>1 && spanY>1->LARGE
                else->STANDARD
            }
        }
    }
}
