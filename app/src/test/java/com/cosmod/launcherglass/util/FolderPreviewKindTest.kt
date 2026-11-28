package com.cosmod.launcherglass.util
import org.junit.Assert.*
import org.junit.Test
class FolderPreviewKindTest {
    @Test fun distinguishesStandardAndStretchedFromActualSpans(){
        assertEquals(FolderPreviewKind.STANDARD,FolderPreviewKind.classify("com.android.launcher3.folder.FolderIcon",1,1))
        assertEquals(FolderPreviewKind.STANDARD,FolderPreviewKind.classify("com.android.launcher3.folder.FlexibleFolderIcon",1,1))
        assertEquals(FolderPreviewKind.STRETCHED,FolderPreviewKind.classify("com.android.launcher3.folder.FolderIcon",2,1))
        assertEquals(FolderPreviewKind.STRETCHED,FolderPreviewKind.classify("com.android.launcher3.folder.FlexibleFolderIcon",1,2))
        assertEquals(FolderPreviewKind.STRETCHED,FolderPreviewKind.classify("com.android.launcher3.folder.big.BigFolderIcon",2,1))
    }
    @Test fun largeFoldersUseTheirOwnNativeType(){
        assertEquals(FolderPreviewKind.LARGE,FolderPreviewKind.classify("com.android.launcher3.folder.big.BigFolderIcon",2,2))
        assertEquals(FolderPreviewKind.LARGE,FolderPreviewKind.classify("com.android.launcher3.folder.FolderIcon",2,2))
    }
    @Test fun doesNotMistakeAppIconsForFolders(){assertNull(FolderPreviewKind.classify("com.android.launcher3.BubbleTextView",2,2))}

    @Test fun keepsReferenceCornerProportionsAtDifferentSizes(){
        assertEquals(23.5f,FolderPreviewKind.STANDARD.cornerRadius(97.5f,97.5f),.001f)
        assertEquals(47f,FolderPreviewKind.STRETCHED.cornerRadius(195f,456f),.001f)
        assertEquals(35f,FolderPreviewKind.LARGE.cornerRadius(228f,232.5f),.001f)
    }
}
