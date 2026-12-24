# Roadmap

Última revisión documental: 2026-12-20. Código de referencia: versión 1.17.0 (`versionCode` 40), Room v26.

## Hecho

- Proyecto Android nativo con Kotlin, Compose, Material 3, navegación, tema oscuro y claro, Room, DataStore, WorkManager e inyección manual.
- Libro local con cuentas, saldos derivados o fechados según el tipo de cuenta, apuntes, transferencias, agrupación, categorías, presupuestos, órdenes permanentes y porcentaje retroactivo de patrimonio por cuenta.
- Inicio con estadísticas, evolución, presupuestos, tasa de ahorro, colchón de liquidez y combinación de efectivo local con el resumen de inversiones de Rumbo.
- Movimientos con cuentas visibles configurables, futuros identificados, saldo diario, filtros y operaciones de inversión enlazadas.
- Automatización de notificaciones con aplicaciones autorizadas, estructuras enseñadas, reglas por comercio, cuentas múltiples, propuestas pendientes, auto-confirmación, compras, dividendos, reinversión y redondeos.
- Cartera compartida con `rumbo-main/`: autenticación de usuario, réplica local, edición offline mediante outbox, sincronización periódica, productos y resúmenes de cartera, panel de Rumbo almacenado para consulta offline.
- Sincronización de cuentas, saldos e histórico compatible con Supabase, incluido `shareBasisPoints`.
- Copias locales cifradas, restauración validada, verificación tras escritura y una copia cifrada en Supabase por usuario.
- Exportación CSV, importación de caja y dividendos desde Trade Republic con vista previa y deduplicación. Importación directa de Neverless: operaciones y saldos, con las mismas reglas que la web.
- Migraciones explícitas de Room desde v1 hasta v26, pruebas de dominio, repositorios, sincronización, copias, importación y migraciones.
- APK de distribución firmado y versiones publicadas hasta la 1.17.0.

## Pendiente

No hay una ficha activa que defina la implementación de estos puntos:

- tipos de cambio automáticos y consolidación multidivisa;
- objetivos financieros;
- avisos del sistema al alcanzar umbrales de presupuesto;
- bloqueo biométrico opcional;
- importación genérica con mapeo de columnas o ficheros XLSX.

La memoria del proyecto conserva pruebas manuales pendientes para funciones ya publicadas:

- dividendos y reinversión creados desde notificaciones;
- rediseño de estructuras y selectores de automatización;
- importación de Neverless y copia cifrada contra Supabase real;
- selección multicuenta en notificaciones;
- porcentaje de patrimonio de cuenta;
- cuentas visibles y cálculo fijo del saldo en Movimientos.

## Decisiones abiertas

- Mercado y bolsa son una dirección futura, no un plan aprobado. El código actual no contiene proveedores de cotizaciones, alta de activos por OpenFIGI ni almacenamiento de claves de mercado. Antes de retomarlo hay que definir alcance, fuentes, costes, límites de uso y qué parte pertenece a Rumbo o al móvil.
- La app no define todavía proveedor, fecha de valoración ni política de histórico para tipos de cambio. Hasta que exista ese contrato, las divisas distintas de la base se excluyen de los totales.
- La importación genérica y XLSX necesita un contrato de columnas, validación, deduplicación y responsabilidad entre móvil y escritorio.
- Objetivos, alertas de presupuesto y biometría necesitan fichas propias con comportamiento, datos y criterios de aceptación. No se presupone su diseño.
