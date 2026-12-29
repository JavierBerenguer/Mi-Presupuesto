# CONTEXT.md — App Android Mi Patrimonio

## Entradas
- Ficha `../tareas/T-XXX.md` y `AGENTS.md` de esta carpeta.
- Referencia: `docs/ESPECIFICACION.md` (solo la sección pertinente), `ARCHITECTURE.md`, `docs/tasks/COMMON.md` (lecciones de UI, tests, regex y codificación; léelo antes de tocar código).

## Trabajo
Kotlin + Compose en `app/src/main/java/com/mipatrimonio/app` (`domain/`, `data/`, `ui/`, `notifications/`).

Decisiones vigentes:
- `applicationId` `com.mipatrimonio.app`; minSdk 26, targetSdk 36, compileSdk 37. AGP 9 trae Kotlin: no apliques `kotlin-android`.
- Dinero en `Long` de unidades menores; cálculos con `BigDecimal`. Saldos y posiciones derivados.
- `allowBackup=false`; las copias son las cifradas de la app. Las notificaciones se interpretan sin depender del banco.
- El porcentaje de patrimonio de una cuenta es retroactivo: se guardan importes reales.
- Carga de datos gradual: sin conversores ni migraciones del histórico; la carga inicial no se toca.
- Las inversiones se calculan en `domain/calc/motor/`, con cuenta y sin ella (con cuenta, el resumen del ordenador queda de reserva: `EnginePortfolioSource`). El motor da las mismas cifras que `motor.py` de la web. Un cambio en uno va también en el otro: se regeneran los casos con `tests/generar_motor.py` de la web (`casos_motor.json.gz`) y tienen que salir 0 diferencias.
- La importación de inversiones (`data/importer/investments/`, solo sin cuenta) sigue a `importar.py` de la web: un cambio en uno va también en el otro. Los casos salen de `tests/generar_importar.py` (`casos_importar.json.gz`).
- Trade Republic se importa igual en la web (`app/trade_republic.py`): mismas reglas e identificadores; un cambio en uno va también en el otro.
- Al cambiar una regla de datos, revisa `BackupValidator` y prueba la copia de extremo a extremo.

## Salidas
Código y pruebas en la rama `codex/t-xxx`; informe en `../tareas/T-XXX.report.md`.

## Comprobación
- `.\gradlew.bat testDebugUnitTest assembleDebug` desde la raíz de la app (no uses `-p` desde fuera: la ruta tiene espacios).
- Tests con reloj y fechas fijas y almacenes propios; en cambios de riesgo, ejecuta la suite más de una vez.
- Release: `versionCode` +1, `versionName` igual a la etiqueta, APK comprobado con `aapt2`.
