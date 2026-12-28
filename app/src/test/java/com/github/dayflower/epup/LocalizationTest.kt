package com.github.dayflower.epup

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class LocalizationTest {
    @Test fun chineseTranslationsCoverEditingControlsAndDynamicMessages() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            assertEquals("色阶", tr("Levels"))
            assertEquals("亮度", tr("Brightness"))
            assertEquals("饱和度", tr("Saturation"))
            assertEquals("图库", tr("Gallery"))
            assertEquals("抖动方案：Bayer 有序抖动", tr("Reduction: Bayer ordered"))
            assertEquals("3 项已选择", tr("3 selected"))
            assertEquals("304 × 400 像素", tr("304 × 400 pixels"))
            assertEquals("压缩：supported", tr("Compression: supported"))
            assertEquals("从图库删除 2 张图片？", tr("Delete 2 images from the gallery?"))
            assertEquals("无法读取设备。该标签不支持 ISO-DEP。", tr("Could not read the keychain. The tag does not support ISO-DEP."))
            assertEquals("抖动预览：最近颜色", tr("Reduction preview: Nearest color"))
            assertEquals("图片已保存到图库。", tr("Image saved to gallery."))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test fun englishRemainsTheSourceLanguage() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            assertEquals("Levels", tr("Levels"))
            assertEquals("Image details", tr("Image details"))
            assertEquals("Reduction: Bayer ordered", tr("Reduction: Bayer ordered"))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
