# Fennec Codec für SJRWS

Dieses Modul ist eine Kopie von `org.eclipse.fennec.codec.rest` aus <https://github.com/eclipse-fennec/emf.codec>, Stand `253e1206fdf7a91f5aff727dd9c43ba68f8385ca`, Lizenz EPL-2.0, Autoren laut den Dateien und der dortigen Historie.

Die Paketnamen sind dieselben. Anwendungen mit den Annotationen von Codec laufen deshalb unverändert, sie brauchen aber nur eines der beiden Bundles.

## Unterschiede zum Original

- `CodecResourceSetFeature` benutzt `ContextValueProvider` statt HK2. Jersey und HK2 sind nicht nötig.
- `CodecResourceSetSupplier` und `CodecResourceSetCleanupFilter` entfallen. Das `ResourceSet` wird freigegeben, wenn der Request ganz fertig ist, auch nach Fehlern und bei Antworten, die erst später geschrieben werden.

Alle anderen Dateien sind unverändert. Neue Stände des Originals lassen sich so mit einem Vergleich der beiden Verzeichnisse übernehmen.
