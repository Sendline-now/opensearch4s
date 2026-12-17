package opensearch4s.fields

import scala.util.matching.Regex

import opensearch4s.json.{JsonBytes, JsonCodec}

private[opensearch4s] object DateOperand:
  private val DateTime: Regex = """"([+-]?\d{4,}-\d\d-\d\dT\d\d:\d\d)(:\d\d)?(\.\d+)?(Z|[+-]\d\d(?::?\d\d)?)?"""".r

  def precise[V](codec: JsonCodec[V]): JsonCodec[V] =
    JsonCodec.instance((out, value) => out.writeRawVal(complete(JsonBytes.writeString(value)(using codec)).getBytes("UTF-8")), codec.decode)

  private def complete(json: String): String =
    json match
      case DateTime(minutes, seconds, fraction, zone) =>
        s""""$minutes${Option(seconds).getOrElse(":00")}${Option(fraction).getOrElse(".").padTo(4, '0')}${Option(zone).getOrElse("")}""""
      case other                                      => other
