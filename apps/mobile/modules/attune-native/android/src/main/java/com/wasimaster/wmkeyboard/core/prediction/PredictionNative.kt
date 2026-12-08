package com.wasimaster.wmkeyboard.core.prediction

/** Minimal bridge to the MIT-licensed WM Keyboard engine's exported JNI symbols. */
internal object PredictionNative {
  init {
    System.loadLibrary("wm_engine_jni")
  }

  external fun lmOpen(path: String): Long
  external fun lmClose(model: Long)
  external fun lmSessionOpen(model: Long): Long
  external fun lmSessionClose(session: Long)
  external fun lmSetContext(session: Long, register: Int, field: Int, lang: Int, words: Array<String>)
  external fun lmScores(session: Long, words: Array<String>): FloatArray
  external fun lmTop(session: Long, k: Int, minLogprob: Float): Array<Any>
}
