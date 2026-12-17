package opensearch4s.json

import com.github.plokhotnyuk.jsoniter_scala.core.JsonReader

private[opensearch4s] object JsonFields:

  inline def foreach(in: JsonReader)(inline read: Int => Unit): Unit =
    if in.isNextToken('{')
    then
      if !in.isNextToken('}')
      then
        in.rollbackToken()
        while
          read(in.readKeyAsCharBuf())
          in.isNextToken(',')
        do ()
        if !in.isCurrentToken('}') then in.objectEndOrCommaError()
    else in.decodeError("expected an object")

  inline def foreachOr(in: JsonReader)(inline read: Int => Boolean)(inline unknown: String => Unit): Unit =
    if in.isNextToken('{')
    then
      if !in.isNextToken('}')
      then
        in.rollbackToken()
        while
          in.setMark()
          if !read(in.readKeyAsCharBuf())
          then
            in.rollbackToMark()
            unknown(in.readKeyAsString())
          in.isNextToken(',')
        do ()
        if !in.isCurrentToken('}') then in.objectEndOrCommaError()
    else in.decodeError("expected an object")

  inline def foreachKey(in: JsonReader)(inline read: String => Unit): Unit =
    if in.isNextToken('{')
    then
      if !in.isNextToken('}')
      then
        in.rollbackToken()
        while
          read(in.readKeyAsString())
          in.isNextToken(',')
        do ()
        if !in.isCurrentToken('}') then in.objectEndOrCommaError()
    else in.decodeError("expected an object")

  inline def foreachElement(in: JsonReader)(inline read: => Unit): Unit =
    if in.isNextToken('[')
    then
      if !in.isNextToken(']')
      then
        in.rollbackToken()
        while
          read
          in.isNextToken(',')
        do ()
        if !in.isCurrentToken(']') then in.arrayEndOrCommaError()
    else in.decodeError("expected an array")

  def nullable[A](in: JsonReader)(read: JsonReader => A): Option[A] =
    if in.isNextToken('n')
    then in.readNullOrError(None, "expected a value or null")
    else
      in.rollbackToken()
      Some(read(in))
