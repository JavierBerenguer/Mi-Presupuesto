import argparse
import io
import json
import sys
import warnings
from datetime import datetime
from pathlib import Path

from openpyxl import load_workbook


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("web", type=Path)
    parser.add_argument("--check", type=Path, help="Compara un XLSX de Android con el caso web")
    args = parser.parse_args()
    sys.path.insert(0, str(args.web.resolve()))
    from app.plantilla import mis_datos

    products = [
        dict(id="a", nombre="Fondo & <Europa> 🚀", tipo="fondo", identificador="FONDO-A",
             codigo="A", fuente="morningstar", moneda="USD", entidad="Gestora", ter=0.0015, riesgo=4),
        dict(id="b", nombre="Fondo B", tipo="fondo", codigo="FONDO-B", fuente="yahoo"),
        dict(id="c", nombre="=Valor manual", tipo="inmueble", fuente="manual"),
    ]
    account = dict(id="bank-product", cuentaAppId="bank", nombre="Bróker & ahorro", tipo="efectivo")

    def movement(day, tipo, importe, **fields):
        return dict(fecha=f"2025-01-{day:02d}", tipo=tipo, producto="a", importe=importe, **fields)

    movements = [
        movement(1, "compra", 100.25, unidades=10.1234567891, comision=0.25, cuenta_id="bank",
                 nota="Uno & <dos> 🚀\nTres"),
        movement(2, "comision", 1.1, comision=0),
        movement(2, "dividendo", 2.3, retencion=0, nota="=1+1"),
        movement(3, "dividendo", 3.4),
        movement(4, "venta", 20, unidades=1, retencion=0.3),
        movement(5, "traspaso", 30, destino="b", unidades=2, unidadesDestino=4),
        movement(6, "ajuste", 0, unidades=7.1),
    ]
    valuations = [dict(producto="c", fecha="2025-01-02", valor=900)]
    source = dict(productos=products, movimientos=movements, valoraciones=valuations)
    web = load_workbook(io.BytesIO(mis_datos(source | {"productos": products + [account]})))

    def rows(sheet):
        return [[v.date().isoformat() if isinstance(v, datetime) else v for v in row]
                for row in sheet.values if any(v is not None for v in row)]

    expected = {"Movimientos": rows(web["Movimientos"]), "Productos": rows(web["Productos"])[:-1]}
    if args.check is None:
        fixture = {"cartera": source, "cuenta": account, "hojas": expected}
        Path(__file__).with_name("casos_excel.json").write_text(
            json.dumps(fixture, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        return

    with warnings.catch_warnings():
        warnings.simplefilter("error")
        android = load_workbook(args.check)
    assert android.sheetnames == list(expected)
    for name, reference in expected.items():
        sheet, web_sheet = android[name], web[name]
        assert rows(sheet) == reference, (name, rows(sheet), reference)
        assert sheet.freeze_panes == web_sheet.freeze_panes
        assert sheet.row_dimensions[1].height == web_sheet.row_dimensions[1].height
        assert {k: v.width for k, v in sheet.column_dimensions.items()} == {
            k: v.width for k, v in web_sheet.column_dimensions.items()}
        assert sheet["A1"].fill.fgColor.rgb[-6:] == web_sheet["A1"].fill.fgColor.rgb[-6:]
        assert sheet["A1"].font.b and sheet["A1"].alignment.vertical == "center"
        for row in sheet.iter_rows(min_row=2):
            for cell in row:
                assert cell.data_type != "f"
                assert cell.number_format == web_sheet[cell.coordinate].number_format
    print("openpyxl: ambas hojas, valores y formatos correctos; sin avisos")


if __name__ == "__main__":
    main()
