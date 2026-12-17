package opensearch4s.fields

import scala.util.Try

import opensearch4s.json.{JsonCodec, JsonError, RawJson}

private[opensearch4s] object KeywordKey:

  def reading[V](codec: JsonCodec[V]): BucketKey[V] =
    if codec eq JsonCodec.string
    then codec.decode
    else in => valueOf(RawJson.codec.decode(in))(using codec)

  private def valueOf[V](key: RawJson)(using JsonCodec[V]): V =
    try key.as[V]
    catch case refused: JsonError => Try(RawJson(key.as[String]).as[V]).getOrElse(throw refused)
