package com.example.agentdeepseek.workspace.model.dto;

/**
 * 文件「能不能按文本打开」的判定结果（编辑器 / 预览的二进制守卫）。
 *
 * <p>为什么需要它：按文本读取的接口会把整份字节按猜出来的编码转成字符串，
 * 二进制文件转出来就是一屏乱码（xlsx 会显示成 PK / docProps / xl/worksheets 的碎片）——
 * 既看不了，又白占一份内存与 JSON 体积。判定必须发生在读取<b>之前</b>，
 * 由前端据此渲染占位卡片（用默认程序打开 / 在文件夹中显示），而不是把乱码塞进编辑器。</p>
 *
 * @param exists       文件是否存在（false 时其余字段无意义）
 * @param size         字节数
 * @param textOpenable 能否按文本打开（false 时前端不要进编辑器）
 * @param kind         文件类别：text / office / pdf / image / archive / executable / media / binary / too-large / missing
 * @param hint         不能按文本打开的原因与替代做法（可直接展示给用户；textOpenable=true 时为空串）
 */
public record FileInspectDto(boolean exists, long size, boolean textOpenable, String kind, String hint) {
}