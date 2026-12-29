package com.github.dayflower.epup

import java.util.Locale

// Lightweight UI translation layer. English literals stay in the source; when the
// active locale is Chinese every displayed label passes through this table.
internal object AppText {
    private val zh: Map<String, String> =
        mapOf(
            "Reading keychain…" to "正在读取设备…",
            "No system image picker is available." to "没有可用的系统图片选择器。",
            "Discard this image?" to "放弃这张图片？",
            "Keep editing" to "继续编辑",
            "Discard" to "放弃",
            "Saving image…" to "正在保存图片…",
            "Updating saved image…" to "正在更新已保存的图片…",
            "Image saved to gallery." to "图片已保存到图库。",
            "Image updated in gallery." to "图库中的图片已更新。",
            "Rendering all reduction variants…" to "正在渲染全部抖动方案…",
            "Loading saved reductions…" to "正在加载已保存的方案…",
            "Loading saved image…" to "正在加载已保存的图片…",
            "Loading saved original…" to "正在加载已保存的原图…",
            "The saved original is missing." to "找不到已保存的原图。",
            "Delete this image from the gallery?" to "从图库删除这张图片？",
            "Deleting images…" to "正在删除图片…",
            "Some images could not be deleted." to "部分图片无法删除。",
            "Could not prepare the upload." to "无法准备上传。",
            "Cancel selection" to "取消选择",
            "Gallery" to "图库",
            "Settings" to "设置",
            "Image details" to "图片详情",
            "Edit photo" to "编辑图片",
            "Adjust photo" to "调整图片",
            "Transfer to keychain" to "传输到墨水屏",
            "Delete selected images" to "删除所选图片",
            "Read another tag" to "读取其他设备",
            "Select images" to "选择图片",
            "Change photo" to "更换图片",
            "More options" to "更多选项",
            "Ready to transfer" to "可以传输",
            "Open gallery" to "打开图库",
            "Hide tag details" to "隐藏设备信息",
            "Tag details" to "设备信息",
            "Hold the keychain against the phone" to "将墨水屏贴近手机",
            "Place it against the back of your phone to identify it." to "将设备贴近手机背面以识别。",
            "Try again" to "重试",
            "Choose another photo" to "选择其他图片",
            "Hide reduction options" to "隐藏抖动选项",
            "Reduction options" to "抖动选项",
            "Reduction" to "抖动方案",
            "Re-edit" to "重新编辑",
            "Resize" to "尺寸调整",
            "Hide image adjustments" to "隐藏图像调节",
            "Image adjustments" to "图像调节",
            "Preview all reductions" to "预览全部抖动方案",
            "Retry save" to "重试保存",
            "Save to gallery" to "保存到图库",
            "Colour controls are applied to the sampled image before the panel palette reduction." to "颜色调节会在映射到屏幕调色板前应用到采样图像。",
            "Reset adjustments" to "重置调节",
            "Move the picture inside the visible panel area. Positive values move it right or down." to "在可见面板区域内移动画面，正值向右或向下。",
            "Horizontal offset" to "水平偏移",
            "Vertical offset" to "垂直偏移",
            "Reset centering" to "重置居中",
            "Reset centering" to "重置居中",
            "Bayer matrix size" to "Bayer 矩阵大小",
            "Scan direction" to "扫描方向",
            "Error diffusion strength" to "误差扩散强度",
            "Rotate 90° clockwise" to "顺时针旋转 90°",
            "Mirror horizontally" to "水平镜像",
            "Drag to move · Pinch to zoom" to "拖动移动 · 双指缩放",
            "This tag has no compatible color palette." to "此设备没有兼容的调色板。",
            "No saved images yet." to "还没有保存的图片。",
            "System default" to "跟随系统",
            "App language" to "应用语言",
            "English" to "English",
            "Transfer" to "传输",
            "Compression" to "压缩",
            "Image centering (write only)" to "画面居中（仅影响写入）",
            "Display refresh" to "屏幕刷新",
            "The transfer screen uses past refresh times to estimate progress." to "传输页面会用历史刷新耗时估算进度。",
            "Reset refresh estimates" to "重置刷新耗时估算",
            "Reset saved refresh estimates?" to "重置已保存的刷新耗时估算？",
            "Saved refresh estimates cleared." to "已清除刷新耗时估算。",
            "Reset refresh estimates?" to "重置刷新耗时估算？",
            "Reset" to "重置",
            "Check the image on the keychain display." to "请查看墨水屏上显示的图像。",
            "Back to image details" to "返回图片详情",
            "Retry transfer" to "重试传输",
            "Preparing image for transfer…" to "正在准备传输图像…",
            "Hold the keychain against the phone to begin." to "将墨水屏贴近手机以开始。",
            "Checking the keychain…" to "正在检查设备…",
            "Display update complete." to "屏幕更新完成。",
            "The NFC exchange failed." to "NFC 通信失败。",
            "The keychain moved out of range. The display update could not be confirmed." to "设备离开了感应范围，无法确认屏幕是否刷新完成。",
            "The keychain moved out of range during transfer." to "传输过程中设备离开了感应范围。",
            "The keychain moved out of range before the transfer started." to "传输开始前设备离开了感应范围。",
            "NFC unavailable" to "NFC 不可用",
            "This phone has no NFC adapter." to "此手机没有 NFC 适配器。",
            "NFC is turned off" to "NFC 已关闭",
            "Open NFC settings" to "打开 NFC 设置",
            "Reduction preview" to "抖动预览",
            "Original" to "原图",
            "Close" to "关闭",
            "All reduction previews" to "全部抖动方案预览",
            "Nearest color" to "最近颜色",
            "Floyd–Steinberg" to "Floyd–Steinberg",
            "Bayer ordered" to "Bayer 有序抖动",
            "Jarvis–Judice–Ninke" to "Jarvis–Judice–Ninke",
            "Stucki" to "Stucki",
            "Atkinson" to "Atkinson",
            "Left to right" to "从左到右",
            "Right to left" to "从右到左",
            "Alternating (serpentine)" to "交替（蛇形）",
            "Compress when smaller" to "较小时压缩",
            "Always use literal-only LZO1X" to "始终使用纯字面量 LZO1X",
            "Crop" to "裁剪",
            "Fit" to "适应",
            "Stretch" to "拉伸",
            "Adjust" to "调整",
            "Off" to "关闭",
            "Hipoink Einky 1.54 inch (4 colors)" to "Hipoink Einky 1.54 英寸（四色）",
            "Hipoink Einky 1.54 inch (6 colors)" to "Hipoink Einky 1.54 英寸（六色）",
            "Hipoink Einky 3S (6 colors)" to "Hipoink Einky 3S（六色）",
            "Unrecognized A0 and D1 combination." to "无法识别的 A0 和 D1 配置组合。",
            "Unsupported C0 vendor value." to "不支持的 C0 厂商值。",
            "This four-color configuration has no verified upload path." to "此四色配置没有经过验证的上传路径。",
            "There is no verified raw D2 upload path." to "没有经过验证的原始 D2 上传路径。",
            "The compression capability could not be determined." to "无法确定设备的压缩能力。",
            "No compatible palette." to "没有兼容的调色板。",
            "The destination profile does not match the saved image." to "目标设备类型与已保存的图片不匹配。",
            "The NFC deadline expired." to "NFC 操作超时。",
            "Destination check failed." to "目标设备检查失败。",
            "Transfer interrupted. Start a new upload from the beginning." to "传输中断，请从头开始新的上传。",
            "Display refresh could not be confirmed." to "无法确认屏幕刷新完成。",
            "The tag does not support ISO-DEP." to "该标签不支持 ISO-DEP。",
            "Android invalidated the NFC tag connection." to "Android 已使 NFC 标签连接失效。",
            "The NFC session ended when the app left the foreground." to "应用离开前台时 NFC 会话已结束。",
            "Photo position in the display crop" to "显示裁剪区域中的照片位置",
            "About" to "关于",
            "About epup-3s" to "关于 epup-3s",
            "Original project" to "原始项目",
            "Modified project" to "修改项目",
            "Author: dayflower" to "作者：dayflower",
            "Author: SnDream" to "作者：SnDream",
            "Open original project on GitHub" to "在 GitHub 上打开原始项目",
            "Open modified project on GitHub" to "在 GitHub 上打开修改项目",
            "Could not open the link." to "无法打开链接。",
            "Back" to "返回",
            "Empty" to "空",
            "Absent" to "无",
            "Levels" to "色阶",
            "Brightness" to "亮度",
            "Saturation" to "饱和度",
            "Zoom" to "缩放",
            "Apply" to "应用",
            "Language" to "语言",
            "Done" to "完成",
            "Default" to "默认",
            "Cancel" to "取消",
            "Delete" to "删除",
            "Could not create the gallery entry." to "无法创建图库条目。",
            "Could not decode the starter sample." to "无法解码内置样张。",
            "Could not publish the gallery entry." to "无法发布图库条目。",
            "Could not save the PNG." to "无法保存 PNG。",
            "Could not stage the existing gallery entry." to "无法暂存现有图库条目。",
            "Could not install the gallery sample." to "无法安装内置样张。",
            "Get Config Info returned no complete status word." to "设备配置信息没有完整的状态字。",
            "Get Config Info failed." to "读取设备配置信息失败。",
            "Incomplete configuration TLV header." to "设备配置 TLV 头不完整。",
            "Duplicate E0 logical color." to "E0 中存在重复的逻辑颜色。",
            "Duplicate E0 pixel code." to "E0 中存在重复的像素码。",
            "E0 colors are incompatible with the profile." to "E0 颜色与设备配置不兼容。",
            "E0 is missing white." to "E0 调色板缺少白色。",
            "Invalid E0 table length." to "E0 调色板长度无效。",
            "Unsupported E0 header. Expected 46 E0." to "不支持的 E0 头，应为 46 E0。",
            "The four-color E0 format has yet to be verified." to "四色 E0 格式尚未验证。",
            "The frame must contain a whole number of bytes." to "图像帧的字节数必须为整数。",
            "The frame must split evenly between the destination regions." to "图像帧必须能平均分配到各目标区域。",
            "The panel width must contain a whole number of packed bytes." to "面板宽度必须能整除打包后的整字节。",
            "The panel height must contain a whole number of packed bytes." to "面板高度必须能整除打包后的整字节。",
            "The destination palette cannot represent the image." to "目标调色板无法表示该图像。",
            "The saved PNG contains an unmapped color." to "已保存的 PNG 含有未映射的颜色。",
            "The saved reduction variant is missing." to "找不到已保存的抖动方案。",
            "The write image contains an unmapped colour." to "写入图像含有未映射的颜色。",
            "Unexpected refresh status." to "刷新状态异常。",
        )

    fun tr(text: String): String {
        if (Locale.getDefault().language != "zh") return text
        zh[text]?.let { return it }
        Regex("^(\\d+) selected$").matchEntire(text)?.let { return "${it.groupValues[1]} 项已选择" }
        Regex("^Reduction: (.+)$").matchEntire(text)?.let { return "抖动方案：${tr(it.groupValues[1])}" }
        Regex("^Reduction preview: (.+)$").matchEntire(text)?.let { return "抖动预览：${tr(it.groupValues[1])}" }
        if (text.endsWith(". Tap to view full screen.")) {
            val title = text.removeSuffix(". Tap to view full screen.")
            return "${tr(title)}，点按全屏查看。"
        }
        if (text.endsWith(" full screen preview. Tap to close.")) {
            val title = text.removeSuffix(" full screen preview. Tap to close.")
            return "${tr(title)} 全屏预览，点按关闭。"
        }
        Regex("^(\\d+) levels$").matchEntire(text)?.let { return "${it.groupValues[1]} 级" }
        Regex("^(\\d+) × (\\d+)$").matchEntire(text)?.let { return "${it.groupValues[1]} × ${it.groupValues[2]}" }
        Regex("^(\\d+) × (\\d+) pixels$").matchEntire(text)?.let { return "${it.groupValues[1]} × ${it.groupValues[2]} 像素" }
        Regex("^Compression: (.+)$").matchEntire(text)?.let { return "压缩：${tr(it.groupValues[1])}" }
        Regex("^Delete (\\d+) images from the gallery\\?$").matchEntire(text)?.let { return "从图库删除 ${it.groupValues[1]} 张图片？" }
        if (text.startsWith("Could not read the keychain. ")) return "无法读取设备。" + tr(text.removePrefix("Could not read the keychain. "))
        if (text.startsWith("Could not prepare the image. ")) return "无法准备图片。" + tr(text.removePrefix("Could not prepare the image. "))
        if (text.startsWith("Could not save the image. ")) return "无法保存图片。" + tr(text.removePrefix("Could not save the image. "))
        if (text.startsWith("Could not preview reductions. ")) return "无法预览抖动方案。" + tr(text.removePrefix("Could not preview reductions. "))
        if (text.startsWith("Could not load reductions. ")) return "无法加载抖动方案。" + tr(text.removePrefix("Could not load reductions. "))
        if (text.startsWith("Could not load the saved image. ")) {
            return "无法加载已保存的图片。" +
                tr(text.removePrefix("Could not load the saved image. "))
        }
        if (text.startsWith("Could not reopen the saved image. ")) {
            return "无法重新打开已保存的图片。" +
                tr(text.removePrefix("Could not reopen the saved image. "))
        }
        val destinationFailed = "Destination check failed."
        if (text.startsWith(destinationFailed)) {
            val detail = text.removePrefix(destinationFailed).trim()
            return "目标设备检查失败。" + tr(detail)
        }
        if (text.startsWith("Transfer interrupted.")) return "传输中断，请从头开始新的上传。"
        val refreshFailed = "Display refresh could not be confirmed."
        if (text.startsWith(refreshFailed)) {
            val detail = text.removePrefix(refreshFailed).trim()
            return "无法确认屏幕刷新完成。" + tr(detail)
        }
        if (text.startsWith("The destination palette cannot represent ")) return "目标调色板无法表示该颜色。"
        if (text.startsWith("Detected ")) return "检测到其他设备类型，请贴近与当前图片匹配的设备。"
        if (text.startsWith("The phone allows ")) return "手机每次通信允许的字节数不足，无法发送此图片。"
        if (text.startsWith("Invalid D3 response")) return "D3 图像分片响应无效。"
        if (text.startsWith("Invalid D4 response")) return "D4 刷新响应无效。"
        if (text.startsWith("Unexpected refresh status")) return "刷新状态异常。"
        if (text.startsWith("Transferring image · ")) {
            return text.replace("Transferring image · ", "正在传输图像 · ").replace("Keep the phone against the keychain.", "请保持手机贴近设备。")
        }
        if (text.startsWith(
                "Updating the keychain display…",
            )
        ) {
            return text
                .replace(
                    "Updating the keychain display…",
                    "正在刷新墨水屏…",
                ).replace("Keep the phone against the keychain.", "请保持手机贴近设备。")
        }
        if (text.startsWith("Shifts the written frame")) return "写入时最多平移 ${ImageOffset.MAX_OFFSET}px；不会改变图像数据或图库预览。"
        if (text.startsWith("$")) return text
        return text
    }
}

internal fun tr(text: String): String = AppText.tr(text)
