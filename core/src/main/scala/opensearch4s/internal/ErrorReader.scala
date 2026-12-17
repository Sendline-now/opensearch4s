package opensearch4s.internal

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

import scala.util.control.NonFatal

import opensearch4s.ErrorDetails
import opensearch4s.http.HttpResponse
import opensearch4s.json.{JsonBytes, JsonFields}

private[opensearch4s] object ErrorReader:
  private val LongestText = 300

  def of(response: HttpResponse): ErrorDetails =
    try JsonBytes.readWith(response.body)(readBody(_, response.status)).getOrElse(unstructured(response))
    catch case NonFatal(_) => unstructured(response)

  private def unstructured(response: HttpResponse): ErrorDetails =
    val text = response.text.trim
    ErrorDetails(response.status, s"http_${response.status}", if text.isEmpty then "the answer has no body" else text.take(LongestText))

  private def readBody(in: JsonReader, status: Int): Option[ErrorDetails] =
    var found = Option.empty[ErrorDetails]
    JsonFields.foreach(in)(length => if in.isCharBufEqualsTo(length, "error") then found = Some(readError(in, status)) else in.skip())
    found

  def readError(in: JsonReader, status: Int): ErrorDetails =
    if in.isNextToken('"')
    then
      in.rollbackToken()
      ErrorDetails(status, s"http_$status", in.readString(null))
    else
      in.rollbackToken()
      var kind     = ""
      var reason   = ""
      var index    = Option.empty[String]
      var roots    = List.empty[ErrorDetails.Cause]
      var causedBy = Option.empty[ErrorDetails.Cause]

      JsonFields.foreach(in) { length =>
        if in.isCharBufEqualsTo(length, "type") then kind = in.readString("")
        else if in.isCharBufEqualsTo(length, "reason") then reason = JsonFields.nullable(in)(_.readString("")).getOrElse("")
        else if in.isCharBufEqualsTo(length, "index") then index = JsonFields.nullable(in)(_.readString(""))
        else if in.isCharBufEqualsTo(length, "caused_by") then causedBy = Some(readCause(in))
        else if in.isCharBufEqualsTo(length, "root_cause") then JsonFields.foreachElement(in) { roots = readCause(in) :: roots }
        else in.skip()
      }

      ErrorDetails(status, kind, reason, index, roots.reverse, causedBy)
  end readError

  def readItemError(in: JsonReader): ErrorDetails =
    val error = readError(in, 500)
    if error.kind == "index_not_found_exception" then error.copy(status = 404) else error

  def readCause(in: JsonReader): ErrorDetails.Cause =
    var cause = ErrorDetails.Cause("", "")

    JsonFields.foreach(in) { length =>
      if in.isCharBufEqualsTo(length, "type") then cause = cause.copy(kind = in.readString(""))
      else if in.isCharBufEqualsTo(length, "reason") then cause = cause.copy(reason = JsonFields.nullable(in)(_.readString("")).getOrElse(""))
      else if in.isCharBufEqualsTo(length, "caused_by")
      then
        val deeper = readCause(in)
        if deeper.reason.nonEmpty then cause = deeper
      else in.skip()
    }

    cause
  end readCause
