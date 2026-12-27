package com.skimgh.kazenahelper

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * 온디바이스(오프라인) 한글 OCR — Google ML Kit 번들 모델.
 * 인식 결과는 원문 그대로 돌려준다. 없는 내용을 지어내지 않는다.
 * 반드시 작업 스레드에서 부를 것(동기 대기).
 */
object MlKitOcr {

    private val recognizer: TextRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }

    fun recognize(bitmap: Bitmap): String {
        val image = InputImage.fromBitmap(bitmap, 0)
        val task = recognizer.process(image)
        val result = Tasks.await(task, 12, TimeUnit.SECONDS)
        return result.text
    }

    /** 원본 비트맵의 일부 영역만 잘라서 인식. */
    fun cropAndRecognize(source: Bitmap, region: SlotOcr.Region): String {
        val w = source.width
        val h = source.height
        if (w <= 0 || h <= 0) return ""
        val x0 = region.x0.coerceIn(0, w - 1)
        val y0 = region.y0.coerceIn(0, h - 1)
        val x1 = region.x1.coerceIn(x0 + 1, w)
        val y1 = region.y1.coerceIn(y0 + 1, h)
        val crop = Bitmap.createBitmap(source, x0, y0, x1 - x0, y1 - y0)
        return try {
            recognize(crop)
        } finally {
            if (crop !== source) crop.recycle()
        }
    }

    /** 큰 스크린샷은 최대 너비 1080px 로 줄여 인식 속도를 맞춘다. */
    fun downscaleForOcr(source: Bitmap, maxWidth: Int = 1080): Bitmap {
        if (source.width <= maxWidth) return source
        val ratio = maxWidth.toFloat() / source.width
        val h = maxOf(1, (source.height * ratio).toInt())
        return Bitmap.createScaledBitmap(source, maxWidth, h, true)
    }

    /**
     * 오버레이 캡처용: 긴 변이 상한을 넘으면 비율 유지 축소본을 돌려준다(원본은 호출자가 recycle).
     * 상한 이하면 원본 그대로. OutOfMemoryError는 호출자가 잡는다.
     */
    fun downscaleToMaxDimension(source: Bitmap, maxDimension: Int = SlotOcr.MAX_OCR_DIMENSION): Bitmap {
        val (w, h) = SlotOcr.scaledDimensions(source.width, source.height, maxDimension)
        if (w == source.width && h == source.height) return source
        return Bitmap.createScaledBitmap(source, w, h, true)
    }
}
