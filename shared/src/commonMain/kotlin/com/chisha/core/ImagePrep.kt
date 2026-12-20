package com.chisha.core

/**
 * 把「file://…」的图读出来，压成一段能直接塞进 OCR 接口的 JPEG 字节。
 *
 * 手机拍的菜单动辄四五兆，各家 OCR 接口限制 1~7MB，原样传既容易被拒，也要多等好几秒；
 * 统一缩到长边 1600、质量 85，一般 300~500KB，字还看得清。
 */
expect fun prepareOcrImage(uri: String): ByteArray?
