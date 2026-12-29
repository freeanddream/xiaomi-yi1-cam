package com.prefree.yi1cam.protocol

/**
 * 샤오미 Yi 1세대(Ambarella A7LS) TCP 7878 포트 스트림용 JSON 파서.
 * 카메라는 개행 없이 여러 JSON 객체를 연속으로 보낼 수 있으므로
 * 중괄호 깊이와 문자열 이스케이프를 추적해 완전한 JSON 객체 단위로 분리한다.
 */
class YiJsonStreamParser {
    private val buffer = StringBuilder()
    private var depth = 0
    private var inString = false
    private var escapeNext = false
    private var objectStarted = false

    fun feed(chunk: String): List<String> {
        val completed = mutableListOf<String>()
        for (ch in chunk) {
            if (!objectStarted) {
                if (ch == '{') {
                    objectStarted = true
                    depth = 1
                    inString = false
                    escapeNext = false
                    buffer.clear()
                    buffer.append(ch)
                }
                continue
            }

            buffer.append(ch)
            if (inString) {
                if (escapeNext) {
                    escapeNext = false
                } else if (ch == '\\') {
                    escapeNext = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            completed.add(buffer.toString())
                            buffer.clear()
                            objectStarted = false
                        }
                    }
                }
            }
        }
        return completed
    }

    fun reset() {
        buffer.clear()
        depth = 0
        inString = false
        escapeNext = false
        objectStarted = false
    }
}
