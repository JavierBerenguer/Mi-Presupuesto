# Arquitectura de Mi Patrimonio

Mi Patrimonio es la versión Android de una sola herramienta financiera. La versión móvil mantiene el libro de caja y la automatización local; la versión web y de escritorio, en `rumbo-main/`, mantiene la cartera. Ambas comparten cuentas, saldos e inversiones mediante Supabase.

La aplicación es offline-first. Room y DataStore permiten usar las funciones locales sin conexión. Supabase es opcional para el libro de caja, pero necesario para compartir la cartera y los paneles de Rumbo.

## Plataforma

- Kotlin, Jetpack Compose y Material 3, con MVVM y reglas separadas del framework Android.
- Inyección manual en `AppContainer`.
- Room, DataStore, Coroutines y Flow para datos locales; WorkManager para recordatorios y sincronización.
- Versión 1.17.0 (`versionCode` 40), `minSdk` 26, `targetSdk` 36 y `compileSdk` 37.
- Gradle 9.7.1, AGP 9.4.1 con Kotlin integrado, Kotlin 2.4.20, Compose BOM 2026.09.00 y Room 2.8.5.
- `applicationId` `com.mipatrimonio.app`; el tipo de compilación `prueba` añade el sufijo `.prueba`.
- Interfaz en español, modo oscuro por defecto y modo claro disponible.

## Capas

El código principal está en `app/src/main/java/com/mipatrimonio/app`:

```text
domain/         modelos, cálculos, casos de uso y reconocimiento de notificaciones
data/db/        entidades, DAO y migraciones de Room
data/repository repositorios del libro local, ajustes, recurrentes y notificaciones
data/sync/      autenticación, réplica con Supabase, cartera y almacenamiento remoto
data/backup/    copia, validación, serialización y cifrado
data/importer/  CSV y planificación de la importación de Trade Republic
data/export/    exportación CSV del libro local
notifications/ NotificationListenerService y avisos de automatización
ui/             pantallas, ViewModels, navegación, componentes, gráficos y tema
```

Las pantallas dependen de ViewModels. Los ViewModels usan repositorios y reglas de dominio; no hacen llamadas directas a Supabase ni al sistema de notificaciones.

La navegación principal tiene cinco destinos: Inicio, Movimientos, Presupuestos, Cartera y Más. Las rutas secundarias cubren cuentas, categorías, órdenes permanentes, copias, importación de Trade Republic, importación de Neverless, ajustes, automatización de notificaciones y sincronización.

## Dinero y reglas financieras

- Los importes se guardan como `Long` en unidades menores. Los decimales siguen ISO 4217; BTC y ETH usan ocho. Las cantidades, precios y cálculos intermedios usan `BigDecimal` con `DECIMAL128`.
- La conversión a unidades menores redondea con `HALF_EVEN`. No se usan `Float` ni `Double` para decisiones financieras.
- Una cuenta con `useInApp=true` deriva su saldo del saldo inicial, apuntes ejecutados, transferencias y movimientos de liquidez de la cartera. Una cuenta externa usa su último saldo fechado y aplica después los movimientos de liquidez que correspondan.
- Las transferencias conservan por separado el importe de origen y el de destino. No son ingreso ni gasto.
- Las compras y ventas de inversión tampoco son ingreso ni gasto. Dividendos y comisiones sí alimentan las estadísticas con su signo financiero; las retenciones se conservan aparte.
- Los presupuestos admiten periodos semanal, mensual, trimestral, semestral, anual y único, varias categorías, inclusión opcional de subcategorías y un umbral de aviso configurable. Solo cuentan gastos ejecutados en la divisa del presupuesto.
- Los apuntes agrupados se netean para estadísticas y presupuestos, pero cada apunte conserva su efecto en el saldo de su cuenta.
- `shareBasisPoints` guarda entre 0 y 10 000 la parte del patrimonio atribuible al usuario. El porcentaje se aplica de forma retroactiva a patrimonio, estadísticas y presupuestos; los importes originales no se modifican.
- Sin un tipo de cambio explícito, las divisas distintas de la base se excluyen y se muestran como exclusiones. `MoneyMath.convert` exige un tipo positivo; la app no obtiene tipos de cambio automáticamente.
- El patrimonio mostrado en Inicio suma la liquidez local ponderada y, si existe, el resumen de inversiones generado por Rumbo. No hay un modelo de pasivos, por lo que la parte local sigue marcada como parcial.

## Persistencia local

`AppDatabase` está en la versión 26. El esquema exportado se conserva en `app/schemas/` desde la versión 1. Cada transición tiene una migración explícita y `AppDatabase.create` no usa `fallbackToDestructiveMigration`.

Las tablas se agrupan así:

- Libro local: `account`, `account_balance`, `category`, `txn`, `transfer`, `budget` y `budget_category`.
- Automatización: `notification_authorization`, `notification_account_mapping`, `pending_proposal`, `notification_diagnostic`, `notification_structure`, `notification_rule` y `notification_record`.
- Recurrentes: `recurring_rule`.
- Réplica de Rumbo: `sync_perfil`, `sync_producto`, `sync_movimiento` y `sync_resumen`.
- Estado de sincronización: `sync_outbox`, `sync_cursor` y `sync_account_fingerprint`.

Room guarda fechas del dominio como `epochDay`, instantes como milisegundos o texto ISO según el contrato remoto, enumeraciones como texto y decimales sincronizados como texto exacto. Las claves foráneas protegen las referencias históricas. Las cuentas con historial se archivan; las categorías se eliminan solo después de trasladar o limpiar sus referencias según las reglas del repositorio.

DataStore guarda preferencias, entre ellas la divisa base, el tema, la privacidad de importes, la selección de cuentas de Movimientos y la configuración publicable de Supabase. El token de refresco se cifra con una clave AES-GCM de Android Keystore y se escribe en `noBackupFilesDir`.

## Sincronización con Rumbo y Supabase

La app usa Auth, REST y Storage de Supabase mediante HTTPS. Solo acepta una URL `*.supabase.co` y una clave publicable; rechaza claves secretas o `service_role`. Las peticiones autenticadas llevan el JWT del usuario, por lo que el aislamiento depende de las políticas RLS del proyecto compartido.

La sincronización descarga por cursor `updated_at` las tablas `perfiles`, `productos`, `movimientos`, `resumen_cartera`, `cuentas_app` y `saldos_cuenta`. El móvil selecciona el perfil llamado `Principal` o, si no existe, el primero por orden.

El móvil publica:

- cuentas, saldo derivado, histórico de saldo cuando el servidor lo admite y porcentaje de patrimonio;
- saldos fechados de cuentas externas;
- altas, cambios y borrados lógicos de compras, ventas, dividendos y comisiones de inversión.

Los cambios salientes pasan por `sync_outbox`. WorkManager procesa la cola con red disponible, sincroniza al abrir y programa una sincronización cada hora. Las cuentas se publican con una espera de 30 segundos tras cambios locales. Los cursores, huellas y `deleted_at` evitan reenvíos y conservan borrados; un cambio local pendiente no se sobrescribe al bajar la misma fila.

La app conserva en Room los perfiles, productos, movimientos y resúmenes recibidos, por lo que puede mostrar la última cartera sincronizada sin red. Rumbo también publica un panel HTML por perfil; el móvil lo valida, limita a 20 MB y lo guarda en `noBackupFilesDir` para uso offline.

Storage contiene además una única copia móvil cifrada por usuario, codificada en Base64 y limitada a 2 MB una vez codificada.

El CSV de Neverless se lee en memoria y no se sube: el móvil calcula las operaciones y los saldos con las mismas reglas que la web y los envía por la cola normal. Cada operación se reconoce por `extra.neverlessId` y su tipo. Los casos comunes a ambas versiones están en `casos_neverless.json`.

## Copias, exportación e importación

Android Backup está desactivado con `allowBackup=false`.

La copia propia incluye las tablas locales del libro, presupuestos, recurrentes, configuración exportable y automatización de notificaciones. No incluye la réplica de Rumbo ni el estado interno de sincronización. El contenedor comprime el JSON con gzip, deriva una clave con PBKDF2-HMAC-SHA256 (310 000 iteraciones) y cifra con AES-256-GCM. La restauración valida formato, versión, referencias y reglas de agrupación antes de reemplazar datos. La copia local puede verificarse después de escribirla; el mismo contenedor cifrado puede enviarse a Supabase y restaurarse desde allí.

La exportación CSV cubre los datos locales. La importación visible está especializada en el CSV de Trade Republic: presenta una vista previa, detecta duplicados por identificador estable, permite revisar o ignorar filas y no duplica apuntes ya registrados manualmente o por notificación. Los movimientos de inversión se administran en Rumbo; el móvil importa la caja y puede convertir dividendos en movimientos de inversión cuando hay sesión y un producto único con el mismo ISIN. No existe importación XLSX ni un asistente genérico de mapeo.

## Notificaciones bancarias

`BankNotificationListenerService` solo procesa aplicaciones autorizadas. El motor extrae texto sin registrar datos sensibles, reconoce importes y aplica plantillas enseñadas por el usuario. Las estructuras separan el patrón general de las reglas por comercio y pueden crear apuntes, compras o dividendos. También admiten reinversión de dividendos y reglas de redondeo.

Cada aplicación puede usar una cuenta fija o un mapa multicuenta basado en texto normalizado; gana la coincidencia más larga. Un caso no interpretable o incompleto queda pendiente por estructura, regla, cuenta o sincronización. La auto-confirmación es configurable y existe un diagnóstico opcional con muestras controladas por ajuste.

## Trade Republic: hallazgos del CSV de referencia

El fichero estudiado está fuera de Git y contiene datos reales. Estos son solo hallazgos de formato, sin datos personales ni importes:

- Cabecera: `datetime,date,account_type,category,type,asset_class,name,symbol,shares,price,amount,fee,tax,currency,original_amount,original_currency,fx_rate,description,transaction_id,counterparty_name,counterparty_iban,payment_reference,mcc_code`.
- El CSV está en UTF-8, usa punto decimal, fechas ISO y campos entre comillas. La muestra contiene 465 filas entre 2026-01-01 y 2026-08-31 y un único `account_type`, `DEFAULT`.
- `transaction_id` es único en la muestra y actúa como clave natural de deduplicación.
- Mezcla caja (`CASH`), inversión (`TRADING`), eventos corporativos (`CORPORATE_ACTION`) y entregas (`DELIVERY`). Entre los tipos observados están tarjetas, transferencias, intereses, dividendos, compras, ventas, comisiones, entregas, liquidaciones y sus cancelaciones.
- `amount` lleva signo; `fee` y `tax` van en columnas separadas. La muestra tiene tres filas con comisión, 19 con impuestos, cinco con importe original en USD y tipo de cambio, y nueve sin divisa.
- Los activos se identifican por ISIN en `symbol`; `shares` y `price` requieren precisión decimal.
- En `PRIVATE_FUND`, nueve filas `BUY` no llevan importe y nueve filas `PRIVATE_MARKET_BUY` contienen la salida de caja. La orden y la entrega pueden estar separadas por semanas. Para conciliarlas se necesita mismo ISIN, `shares × price` igual al valor absoluto de `amount` con tolerancia de 0,01 EUR, salida anterior o igual a la entrega y consumo de la salida libre más antigua. No deben contarse las dos filas como gasto.
- De 212 pagos con tarjeta, 209 incluyen `mcc_code`; el comercio se obtiene de `description`, no de `counterparty_name`.
- Una transferencia puede ser interna o involucrar a un tercero. La app no la clasifica como transferencia interna sin revisión.

## Pruebas

Las reglas de dominio y las transformaciones de UI tienen pruebas JVM. Los repositorios, Room, copias y migraciones usan Robolectric y bases de datos aisladas. Hay pruebas específicas para cada migración hasta v26, sincronización, cifrado y restauración, importación, notificaciones y cálculos financieros. No hay una suite instrumentada de interfaz.
