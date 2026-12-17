package opensearch4s.json

private[json] final class JsonText private (bytes: Array[Byte]):
  private var at = 0

  private def isOneValue: Boolean =
    var open    = List.empty[Boolean]
    var wanted  = true
    var isValid = true
    var isOver  = false

    while isValid && !isOver
    do
      skipBlanks()

      if wanted
      then
        if take('{')
        then
          skipBlanks()
          if take('}')
          then wanted = false
          else
            open = true :: open
            isValid = key()
        else if take('[')
        then
          skipBlanks()
          if take(']') then wanted = false else open = false :: open
        else
          isValid = scalar()
          wanted = false
      else
        open match
          case Nil               =>
            isOver = true
            isValid = at == bytes.length
          case inObject :: outer =>
            if take(',')
            then
              wanted = true
              skipBlanks()
              if inObject then isValid = key()
            else if take(if inObject then '}' else ']')
            then open = outer
            else isValid = false
    end while

    isValid
  end isOneValue

  private def peek: Int = if at < bytes.length then bytes(at).toInt else JsonText.End

  private def take(symbol: Char): Boolean =
    val found = peek == symbol.toInt
    if found then at += 1
    found

  private def skipBlanks(): Unit =
    while peek == ' ' || peek == '\n' || peek == '\r' || peek == '\t' do at += 1

  private def key(): Boolean =
    string() && {
      skipBlanks()
      take(':')
    }

  private def scalar(): Boolean =
    peek match
      case '"' => string()
      case 't' => word("true")
      case 'f' => word("false")
      case 'n' => word("null")
      case _   => number()

  private def word(text: String): Boolean = text.forall(take)

  private def string(): Boolean =
    var isValid = take('"')

    while isValid && peek != '"'
    do
      if take('\\')
      then isValid = if take('u') then (1 to 4).forall(_ => takeHex()) else "\"\\/bfnrt".exists(take)
      else if peek >= 0 && peek < ' ' || peek == JsonText.End
      then isValid = false
      else at += 1
    end while

    isValid && take('"')
  end string

  private def takeHex(): Boolean =
    val found = Character.digit(peek, 16) >= 0
    if found then at += 1
    found

  private def number(): Boolean =
    take('-'): Unit
    val whole    = take('0') || digits()
    val fraction = !take('.') || digits()
    val exponent = !(take('e') || take('E')) || {
      (take('+') || take('-')): Unit
      digits()
    }
    whole && fraction && exponent
  end number

  private def digits(): Boolean =
    val start = at
    while peek >= '0' && peek <= '9' do at += 1
    at > start

private[json] object JsonText:
  private val End = Int.MinValue

  def isOneValue(bytes: Array[Byte]): Boolean = JsonText(bytes).isOneValue
