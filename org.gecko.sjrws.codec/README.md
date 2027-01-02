# Fennec Codec für SJRWS

Dieses Modul verbindet [Eclipse Fennec Codec](https://github.com/eclipse-fennec/emf.codec) mit SJRWS. Reader, Writer und Annotationen liegen dort im Bundle `org.eclipse.fennec.codec.rest.base`, das weder Jersey noch HK2 braucht. Was es von einer Anbindung erwartet, steht in seiner README.

Hier bleibt nur `ResourceSetFeature`: Es liefert je Request ein `@Context ResourceSet` und gibt es an den `ResourceSetProvider` zurück, der es erzeugt hat, sobald der Request ganz fertig ist, auch nach Fehlern.

`org.eclipse.fennec.codec.rest` ist die Anbindung für Jersey und enthält die Basis ebenfalls. Es darf nicht zusammen mit diesem Modul installiert werden.
