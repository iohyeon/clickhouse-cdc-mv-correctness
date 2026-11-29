package io.github.iohyeon.cdcmv.infra

import java.nio.file.Files
import java.nio.file.Path

/**
 * sql/ 파일 하나. bench/common.sh 의 run_file, query 와 같은 규칙으로 읽는다.
 *
 * - 실행 문장: `--` 로 시작하는 줄을 지우고, `{키}` 를 값으로 바꾼 뒤 `;` 로 나눈다.
 *   SQL 을 해석하지 않고 글자 `;` 로만 나누므로, 문자열 값이나 줄 끝 주석 안에 `;` 가 있으면 문장이 잘못 나뉜다.
 *   sql/ 파일은 이런 `;` 를 쓰지 않는다.
 * - 이름 붙은 질의: `-- name: <이름>` 표시 다음의 설명 주석을 건너뛰고 첫 SELECT 문장을 읽는다.
 */
class SqlScript(private val text: String) {

    fun statements(params: Map<String, String> = emptyMap()): List<String> {
        val body = text.lineSequence()
            .filterNot { it.trimStart().startsWith("--") }
            .joinToString("\n")
        return substitute(body, params).split(";").map { it.trim() }.filter { it.isNotEmpty() }
    }

    val queryNames: Set<String> get() = namedQueries.keys

    fun query(name: String, params: Map<String, String> = emptyMap()): String =
        substitute(namedQueries[name] ?: error("이름 붙은 질의가 없다: $name"), params)

    private val namedQueries: Map<String, String> by lazy {
        NAMED_QUERY.findAll(text).associate { it.groupValues[1] to it.groupValues[2].trim() }
    }

    private fun substitute(sql: String, params: Map<String, String>): String {
        val replaced = params.entries.fold(sql) { acc, (key, value) -> acc.replace("{$key}", value) }
        PLACEHOLDER.find(replaced)?.let { error("값을 받지 못한 자리표시자 ${it.value}") }
        return replaced
    }

    companion object {
        private val NAMED_QUERY = Regex("""-- name: (\w+)\n(?:--.*\n)*(SELECT[^;]+);""")
        private val PLACEHOLDER = Regex("""\{\w+}""")

        fun read(path: Path) = SqlScript(Files.readString(path))
    }
}

/** 실험에 쓰는 sql/ 파일 네 개. 파일 이름은 bench/ 스크립트와 맞춰야 한다 */
class ExperimentSql(dir: Path) {
    /** 테이블과 집계 방식 다섯 가지의 뷰. 자리표시자 {db} */
    val schema = SqlScript.read(dir.resolve("01_schema.sql"))

    /** source_orders 에 주문 버전 이력을 만든다. 자리표시자 {db}, {n} */
    val generate = SqlScript.read(dir.resolve("02_generate.sql"))

    /** 한 버전의 한 묶음을 CDC 테이블 두 개에 넣는다. 자리표시자 {db}, {v}, {batches}, {b} */
    val load = SqlScript.read(dir.resolve("03_load.sql"))

    /** 방식별 PAID 합계 읽기 질의 */
    val queries = SqlScript.read(dir.resolve("04_queries.sql"))
}
