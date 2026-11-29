package io.github.iohyeon.cdcmv.support

import io.github.iohyeon.cdcmv.infra.CdcReplayer
import io.github.iohyeon.cdcmv.infra.ClickHouseClient
import io.github.iohyeon.cdcmv.infra.ExperimentDatabase
import io.github.iohyeon.cdcmv.infra.ExperimentSql
import org.testcontainers.clickhouse.ClickHouseContainer
import java.nio.file.Path

/**
 * 통합 테스트가 함께 쓰는 ClickHouse 컨테이너. 처음 쓰는 순간 한 번 띄운다(단위 테스트만 돌리면 띄우지 않는다).
 * 테스트는 시나리오마다 데이터베이스를 따로 만들어 서로 섞이지 않게 한다.
 */
object ClickHouseFixture {

    /** bench/common.sh 의 IMAGE 와 같아야 한다 */
    const val IMAGE = "clickhouse/clickhouse-server:25.8.33.6"

    // 25.x 이미지는 비밀번호가 빈 default 사용자의 네트워크 접속을 막으므로 비밀번호를 정한다
    private val container by lazy { ClickHouseContainer(IMAGE).withPassword("test").apply { start() } }

    val sql = ExperimentSql(Path.of("sql"))

    val client by lazy { ClickHouseClient.of(container.jdbcUrl, container.username, container.password) }

    val database by lazy { ExperimentDatabase(client, sql) }

    val replayer by lazy { CdcReplayer(client, sql) }
}
