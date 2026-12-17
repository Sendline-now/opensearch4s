package opensearch4s.results

import opensearch4s.json.{FieldNaming, JsonCodec, JsonCodecConfig}

final case class ServerVersion private[opensearch4s] (number: String, distribution: Option[String]) derives JsonCodec

final case class ClusterInfo private[opensearch4s] (name: String, clusterName: String, version: ServerVersion)

object ClusterInfo:
  given config: JsonCodecConfig       = JsonCodecConfig.SnakeCase
  given codec: JsonCodec[ClusterInfo] = JsonCodec.derived

enum HealthStatus:
  case Green, Yellow, Red

object HealthStatus:
  given config: JsonCodecConfig        = JsonCodecConfig.Default.withDiscriminatorNaming(FieldNaming.snakeCase)
  given codec: JsonCodec[HealthStatus] = JsonCodec.derived

final case class ClusterHealth private[opensearch4s] (
    clusterName: String,
    status: HealthStatus,
    timedOut: Boolean,
    numberOfNodes: Int,
    activeShards: Int,
    unassignedShards: Int
)

object ClusterHealth:
  given config: JsonCodecConfig         = JsonCodecConfig.SnakeCase
  given codec: JsonCodec[ClusterHealth] = JsonCodec.derived
