"""Las filas que la web deja en la nube con cada caso de `casos_importar.json.gz`.

    python importar_nube.py <carpeta de la web>

Usa los conversores reales de la web (`app/nube.py`) sobre la cartera de partida, la importada y la repetida.
Solo los casos sin errores: con ellos no se puede confirmar.
"""
import gzip, json, sys
from pathlib import Path
sys.path.insert(0, sys.argv[1])
from app import nube

RECURSOS = Path(__file__).resolve().parents[1] / "resources"


def filas(cartera):
    return {tabla: [conversor(x, "p") for x in cartera[tabla] if not x["id"].startswith("cuenta_app:")]
            for tabla, conversor in nube.CONVERSORES.items()}


raiz = json.loads(gzip.decompress((RECURSOS / "casos_importar.json.gz").read_bytes()))
casos = {c["nombre"]: {"despues": filas(c["despues"]), "repetida": filas(c["repetida"]["cartera"])}
         for c in raiz["casos"] if "despues" in c and not c["previa"]["errores"]}
salida = json.dumps({"antes": filas(raiz["cartera"]), "casos": casos}, ensure_ascii=False, separators=(",", ":"))
(RECURSOS / "casos_importar_nube.json.gz").write_bytes(gzip.compress(salida.encode(), mtime=0))
print(len(casos), "casos")
