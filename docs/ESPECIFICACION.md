# Mi Patrimonio — especificación de producto

Requisitos originales de la app (secciones 2–28 y 30; se conserva su numeración). El método de trabajo está en `CLAUDE.md` y `AGENTS.md` de la carpeta principal. Las decisiones posteriores, en `../CONTEXT.md`, mandan sobre este texto.

## 2. VISIÓN DEL PRODUCTO

### Nombre

Mi Patrimonio

### Concepto

Una aplicación de finanzas personales que combina gestión de presupuestos y seguimiento de inversiones.

Referencias funcionales:

**Mi Presupuesto:**

https://play.google.com/store/apps/details?id=com.onetwoapps.mh

**getquin:**

https://play.google.com/store/search?q=getquin&c=apps

Utiliza estas aplicaciones únicamente como inspiración funcional.

Si puedes acceder a información pública sobre ellas, analiza sus funcionalidades. Si no puedes acceder, trabaja con los requisitos de este documento sin inventar características.

### Objetivo principal

Permitir que una persona controle desde una única aplicación:

- Cuánto dinero tiene.
- Cuánto ingresa y gasta.
- Cómo distribuye sus presupuestos.
- Cuánto tiene invertido.
- Cómo evolucionan sus inversiones.
- Cuál es su patrimonio neto.
- Cómo evoluciona su situación financiera.

---

## 3. REQUISITOS FUNDAMENTALES

La aplicación debe cumplir estas condiciones:

1. Funcionar sin conexión a internet.
2. Utilizar almacenamiento local como sistema principal.
3. Permitir sincronización opcional con Supabase.
4. Tener modo oscuro activado por defecto.
5. Estar completamente en español.
6. Permitir registrar gastos mediante notificaciones bancarias, con autorización explícita del usuario.
7. Gestionar cuentas, presupuestos, inversiones y patrimonio desde una única aplicación.
8. Tener un diseño original, moderno y profesional.
9. Permitir importar y exportar datos.
10. Generar un APK instalable mediante el flujo de trabajo del proyecto.

La ausencia de conexión, Supabase o una API financiera no debe impedir utilizar las funcionalidades esenciales.

### Precisión financiera

No utilices números de coma flotante binaria para almacenar o calcular importes monetarios.

Utiliza representaciones decimales precisas o unidades enteras adecuadas.

Define reglas explícitas de redondeo, conversión de divisas y cálculo de rentabilidad.

---

## 4. ELECCIÓN DE TECNOLOGÍA

Evalúa brevemente:

- Kotlin + Jetpack Compose.
- Flutter.
- React Native.

Elige la tecnología más apropiada considerando:

- Integración con servicios nativos de Android.
- Acceso autorizado a notificaciones.
- Funcionamiento offline.
- Rendimiento.
- Seguridad.
- Facilidad de mantenimiento.
- Compilación de APK.


Si eliges Kotlin, considera:

| Componente | Tecnología |
|---|---|
| Lenguaje | Kotlin |
| Interfaz | Jetpack Compose |
| Arquitectura | MVVM + Clean Architecture |
| Base de datos | Room |
| Preferencias | DataStore |
| Procesos en segundo plano | WorkManager |
| Asincronía | Coroutines y Flow |
| Seguridad | Android Keystore |
| Sincronización opcional | Supabase |

Utiliza únicamente las dependencias necesarias y comprueba su compatibilidad.

No conviertas la elección tecnológica en una investigación interminable.

Una vez elegida la tecnología, continúa con la implementación.

---

# 5. ARQUITECTURA

Diseña una arquitectura modular, mantenible y escalable.

Organiza el proyecto en capas.

### Presentación

Pantallas, componentes visuales, navegación y ViewModels.

### Dominio

Casos de uso, entidades y reglas financieras.

### Datos

Repositorios, base de datos local, importación y exportación.

### Integraciones

APIs financieras, tipos de cambio, notificaciones bancarias y sincronización.

Las pantallas no deben depender directamente de servicios externos.

Utiliza interfaces que permitan sustituir proveedores sin reescribir la aplicación.

No introduzcas complejidad arquitectónica innecesaria.

---

# 6. DISEÑO UX/UI

Propón una identidad visual completamente original.

La aplicación debe transmitir:

- Claridad.
- Profesionalidad.
- Confianza.
- Simplicidad.
- Modernidad.

## Requisitos visuales

- Modo oscuro activado por defecto.
- Modo claro opcional.
- Interfaz en español.
- Diseño adaptable a diferentes pantallas.
- Navegación intuitiva.
- Gráficos legibles.
- Accesibilidad.
- Estados vacíos bien diseñados.
- Indicadores de carga y errores.
- Confirmaciones para operaciones importantes.

Evita interfaces recargadas.

## Navegación principal

Utiliza cinco secciones:

1. Inicio.
2. Movimientos.
3. Presupuestos.
4. Inversiones.
5. Patrimonio.

Los ajustes y las funcionalidades secundarias pueden accederse desde un menú adicional.

Puedes proponer otra estructura si lo consideras.

---

# 7. DASHBOARD PRINCIPAL

La pantalla de inicio debe ofrecer una visión general de las finanzas.

## Información principal

- Patrimonio neto.
- Dinero disponible.
- Valor de inversiones.
- Ingresos del mes.
- Gastos del mes.
- Balance mensual.
- Presupuesto restante.
- Evolución patrimonial.

## Gráficos

Incluye gráficos interactivos para:

- Evolución del patrimonio.
- Ingresos frente a gastos.
- Distribución de gastos.
- Distribución de activos.

Permite seleccionar diferentes periodos:

- Mes.
- Tres meses.
- Seis meses.
- Año.
- Histórico completo.

Los gráficos deben utilizar datos reales de la base de datos.

No utilices cifras ficticias en el funcionamiento normal.

Si necesitas datos de demostración, deben estar claramente identificados y separados de los datos personales.

---

# 8. GESTIÓN DE CUENTAS

Permite crear diferentes cuentas financieras.

Tipos:

- Cuenta corriente.
- Cuenta de ahorro.
- Efectivo.
- Cuenta de inversión.
- Criptomonedas
- Otras cuentas personalizadas.

Cada cuenta debe incluir:

- Nombre.
- Tipo.
- Divisa.
- Saldo inicial.
- Saldo actual calculado.
- Fecha de creación.
- Estado activa o archivada.

El saldo debe derivarse de los movimientos y del saldo inicial, evitando inconsistencias.

Permite transferencias entre cuentas.

Una transferencia interna no debe contabilizarse como ingreso ni como gasto global.

Contempla transferencias entre cuentas de distintas divisas, conservando los importes de origen y destino y el tipo de cambio aplicado.

---

# 9. INGRESOS, GASTOS Y TRANSFERENCIAS

Implementa un sistema completo de movimientos financieros.

## Campos

- Identificador único.
- Tipo de movimiento.
- Importe.
- Divisa.
- Fecha.
- Cuenta.
- Categoría.
- Subcategoría.
- Descripción.
- Comercio o beneficiario.
- Notas.
- Origen del movimiento.
- Fecha de creación y modificación.

El origen puede ser:

- Manual.
- Importación.
- Notificación bancaria.
- Movimiento recurrente.

## Operaciones

Permite:

- Crear.
- Editar.
- Eliminar.
- Buscar.
- Filtrar.
- Ordenar.
- Duplicar movimientos.

Incluye filtros por fecha, importe, cuenta, categoría y tipo.

Las eliminaciones deben mantener la integridad de los saldos y las relaciones financieras.

---

# 10. CATEGORÍAS Y SUBCATEGORÍAS

Implementa categorías personalizables.

Ejemplos iniciales:

### Gastos

- Alimentación.
- Vivienda.
- Transporte.
- Ocio.
- Salud.
- Suscripciones.
- Compras.
- Otros.

### Ingresos

- Nómina.
- Intereses.
- Dividendos.
- Otros ingresos.

Permite crear, editar, archivar y organizar categorías y subcategorías.

Cada categoría puede tener un icono y un color.

No elimines referencias históricas cuando se archive una categoría.

---

# 11. PRESUPUESTOS

Implementa presupuestos mensuales y anuales.

Permite crear presupuestos:

- Globales.
- Por categoría.
- Por subcategoría.

Cada presupuesto debe mostrar:

- Límite establecido.
- Cantidad gastada.
- Cantidad disponible.
- Porcentaje consumido.
- Periodo correspondiente.

Incluye indicadores visuales cuando se alcancen determinados umbrales.

Evita contabilizar transferencias internas como gastos.

Define cómo se gestionan los presupuestos cuando existen movimientos en diferentes divisas.

---

# 12. TRANSACCIONES RECURRENTES

Permite programar movimientos recurrentes.

Ejemplos:

- Nómina.
- Alquiler.
- Hipoteca.
- Suscripciones.
- Seguros.
- Aportaciones periódicas.

Frecuencias:

- Diaria.
- Semanal.
- Mensual.
- Anual.
- Personalizada, si resulta viable.

Cada regla debe incluir:

- Fecha de inicio.
- Próxima ejecución.
- Fecha de finalización opcional.
- Importe.
- Cuenta.
- Categoría.
- Estado.

Evita generar movimientos duplicados.

Permite revisar o confirmar movimientos recurrentes antes de registrarlos automáticamente.

Utiliza WorkManager cuando corresponda, teniendo en cuenta las restricciones de ejecución en segundo plano de Android.

---

# 13. LECTURA AUTOMÁTICA DE NOTIFICACIONES BANCARIAS

Esta es una funcionalidad importante del proyecto.

Quiero que la aplicación pueda detectar notificaciones bancarias de gastos y proponer automáticamente su registro.

## Implementación

Investiga e implementa el mecanismo oficial de Android:

`NotificationListenerService`

La funcionalidad debe requerir que el usuario habilite voluntariamente el acceso a notificaciones en los ajustes del sistema.

No intentes eludir los permisos ni las restricciones de Android.

## Funcionamiento esperado

Cuando llegue una notificación de una aplicación bancaria autorizada:

1. Detectar la notificación.
2. Comprobar que procede de una aplicación incluida en la lista autorizada por el usuario.
3. Extraer únicamente la información necesaria.
4. Identificar posibles importes, divisas, fechas y comercios.
5. Determinar si representa un gasto, ingreso o transferencia.
6. Comprobar si ya existe un movimiento equivalente.
7. Crear una propuesta de movimiento.
8. Permitir que el usuario la confirme, modifique o descarte.

## Configuración

El usuario debe poder:

- Activar o desactivar esta funcionalidad.
- Seleccionar las aplicaciones bancarias autorizadas.
- Asociar una aplicación bancaria con una cuenta.
- Consultar propuestas pendientes.
- Corregir movimientos detectados.

## Motor de interpretación

Diseña un sistema extensible basado en reglas y adaptadores.

Debe permitir añadir patrones específicos para diferentes bancos sin modificar toda la arquitectura.

No presupongas que todas las entidades bancarias utilizan el mismo formato de notificación.

No afirmes compatibilidad con un banco concreto sin haber probado sus formatos reales.

## Seguridad y privacidad

Procesa las notificaciones localmente.

No envíes el texto completo de las notificaciones a servicios externos.

No almacenes información sensible innecesaria.

No recopiles códigos de autenticación, contraseñas ni mensajes ajenos a las aplicaciones expresamente autorizadas.

No actives la lectura automáticamente.

Explica claramente al usuario qué acceso concede y para qué se utiliza.

## Limitaciones

Ten en cuenta que:

- Algunos bancos no muestran importes completos.
- Algunas notificaciones pueden estar ocultas.
- Android puede limitar el acceso.
- Una notificación no garantiza que la operación se haya contabilizado definitivamente.
- Algunas notificaciones pueden corresponder a autorizaciones, devoluciones o movimientos duplicados.

Por ello, utiliza inicialmente un sistema de propuestas pendientes de confirmación.

Implementa pruebas con notificaciones sintéticas.

---

# 14. CARTERA DE INVERSIONES

Implementa una sección dedicada a inversiones.

## Tipos de activos

- Acciones.
- ETF.
- Fondos indexados.
- Fondos de inversión.
- Criptomonedas.

## Carteras

Permite crear varias carteras.

Ejemplos:

- Cartera principal.
- Jubilación.
- Criptomonedas.

Cada cartera puede contener diferentes activos.

## Información de cada activo

- Identificador interno.
- Nombre.
- Símbolo o ticker.
- ISIN cuando corresponda.
- Tipo de activo.
- Mercado.
- Divisa.
- Cantidad.
- Precio medio de adquisición.
- Coste total.
- Valor actual.
- Plusvalía o minusvalía.
- Rentabilidad porcentual.

No utilices únicamente el ticker como identificador universal.

Diferentes mercados pueden compartir símbolos.

## Operaciones de inversión

Permite registrar:

- Compras.
- Ventas.
- Dividendos.
- Comisiones.
- Aportaciones.
- Retiradas.

Conserva el historial completo de operaciones.

El valor de la cartera debe calcularse a partir de las posiciones y sus precios.

Evita introducir manualmente valores agregados que puedan entrar en conflicto con las operaciones registradas.

---

# 15. COTIZACIONES DE MERCADO

Quiero que la aplicación pueda actualizar los precios de los activos.

## Requisitos

Diseña una interfaz abstracta para proveedores de cotizaciones.

Debe permitir conectar diferentes APIs.

Investiga proveedores adecuados para:

- Acciones.
- ETF.
- Fondos de inversión.
- Criptomonedas.
- Tipos de cambio.

Antes de integrar un proveedor, verifica:

- Documentación oficial.
- Disponibilidad.
- Cobertura de activos.
- Límites de uso.
- Condiciones comerciales.
- Licencias.
- Necesidad de credenciales.
- Restricciones de redistribución.
- Frecuencia de actualización.

No supongas que una API gratuita ofrece cotizaciones bursátiles en tiempo real.

Distingue explícitamente entre datos en tiempo real, retrasados y de cierre.

## Funcionamiento offline

Guarda localmente las últimas cotizaciones disponibles.

Muestra:

- Precio.
- Divisa.
- Fecha y hora de actualización.
- Estado de actualización.

Si no existe conexión, utiliza el último precio disponible e informa de su antigüedad.

Si no hay proveedor configurado, permite introducir precios manualmente.

La aplicación debe seguir funcionando aunque ninguna API esté disponible.

No incluyas claves privadas dentro del APK.

---

# 16. DIVIDENDOS Y RENTABILIDAD

Implementa el registro de dividendos.

Campos:

- Activo.
- Fecha.
- Importe bruto.
- Retenciones.
- Importe neto.
- Divisa.
- Cuenta de destino.

Permite consultar dividendos por activo, cartera y periodo.

Calcula la rentabilidad de las inversiones distinguiendo:

- Rentabilidad no realizada.
- Rentabilidad realizada.
- Dividendos.
- Comisiones.
- Efecto de las divisas.

Define explícitamente las fórmulas utilizadas.

No mezcles rentabilidad simple con rentabilidad ponderada por tiempo o por dinero sin identificar cada métrica.

No implementes métricas avanzadas incorrectamente solo para completar una funcionalidad.

---

# 17. PATRIMONIO NETO

Esta sección debe integrar toda la información financiera.

Fórmula general:

**Patrimonio neto = Activos - Pasivos**

## Activos

- Efectivo.
- Cuentas bancarias.
- Inversiones.
- Otros activos incorporados en futuras versiones.

## Pasivos

Prepara el modelo de datos para incorporar:

- Préstamos.
- Hipotecas.
- Tarjetas de crédito.
- Otras deudas.

Si la gestión de pasivos no forma parte del MVP, identifica el patrimonio mostrado como parcial cuando existan deudas no registradas.

## Visualizaciones

- Patrimonio actual.
- Evolución histórica.
- Distribución por tipo de activo.
- Distribución por divisa.
- Distribución por cuenta.
- Distribución por cartera.

Evita contabilizar dos veces el efectivo mantenido en cuentas de inversión.

---

# 18. MULTIDIVISA

La aplicación debe permitir trabajar con diferentes monedas.

Define una divisa principal configurable.

Por defecto, utiliza EUR, pero permite cambiarla.

Cada operación debe conservar su divisa original.

Implementa conversiones utilizando tipos de cambio identificables y fechados.

Nunca sobrescribas el importe original después de una conversión.

Las conversiones históricas deben utilizar una política explícita y consistente.

Si no existe un tipo de cambio disponible, informa de ello en lugar de inventarlo.

---

# 19. OBJETIVOS FINANCIEROS

Permite crear objetivos de ahorro e inversión.

Ejemplos:

- Fondo de emergencia.
- Vacaciones.
- Entrada de una vivienda.
- Jubilación.

Cada objetivo debe incluir:

- Nombre.
- Importe objetivo.
- Divisa.
- Fecha objetivo opcional.
- Progreso.
- Cuentas o activos vinculados, si corresponde.

Evita contabilizar dos veces el dinero asignado a objetivos.

Los objetivos representan una asignación o seguimiento, no necesariamente nuevos activos.

---

# 20. IMPORTACIÓN Y EXPORTACIÓN

Implementa importación de:

- CSV.
- XLSX.

Permite seleccionar archivos mediante el selector de documentos de Android. Tienes un archivo .csv para que veas como exporta Trade republic los movimientos

## Importación

Incluye:

- Vista previa.
- Detección configurable de columnas.
- Selección de formato de fecha.
- Selección de separador decimal.
- Asociación de cuentas.
- Asociación de categorías.
- Detección de duplicados.
- Confirmación antes de importar.
- Informe de errores.

No asumas que todos los bancos utilizan el mismo formato.

## Exportación

Permite exportar:

- Movimientos.
- Cuentas.
- Presupuestos.
- Inversiones.
- Operaciones.
- Dividendos.

Utiliza formatos documentados.

## Copias de seguridad

Implementa copias de seguridad locales.

La copia debe preservar los datos necesarios para reconstruir la aplicación.

Incluye versionado del formato y mecanismos de validación.

Protege las copias que contengan datos sensibles mediante cifrado apropiado.

No exportes secretos, tokens ni claves privadas.

Prueba que una copia exportada pueda restaurarse correctamente.

---

# 21. SINCRONIZACIÓN OPCIONAL CON SUPABASE

Quiero utilizar Supabase como posible backend.

La aplicación debe funcionar completamente sin Supabase.

## Requisitos

La base de datos local debe ser la fuente operativa para la interfaz.

La sincronización debe ejecutarse en segundo plano cuando exista conectividad y el usuario la haya habilitado.

Implementa:

- Autenticación cuando sea necesaria.
- Asociación de datos con el usuario.
- Sincronización incremental.
- Registro de modificaciones.
- Gestión de eliminaciones.
- Reintentos.
- Resolución de conflictos.
- Recuperación después de interrupciones.

No utilices una política de última escritura sin analizar sus consecuencias para datos financieros.

Las transacciones y operaciones de inversión deben contar con identificadores estables y reglas de sincronización que eviten duplicados.

## Seguridad de Supabase

Utiliza Row Level Security.

Cada usuario únicamente debe poder acceder a sus propios datos.

Nunca incluyas claves administrativas o `service_role` en el APK.

Las claves públicas deben utilizarse exclusivamente con políticas de seguridad correctamente configuradas.

Si no dispongo de un proyecto Supabase configurado, implementa la arquitectura y deja documentados los pasos necesarios para conectarlo posteriormente.

No inventes credenciales.

No actives servicios de pago sin mi autorización.

---

# 22. MODELO DE DATOS

Diseña un modelo relacional completo.

Como mínimo, considera entidades equivalentes a:

- UserSettings.
- Account.
- Category.
- Transaction.
- Transfer.
- Budget.
- RecurringTransaction.
- Portfolio.
- Asset.
- InvestmentOperation.
- Position.
- Dividend.
- AssetPrice.
- ExchangeRate.
- FinancialGoal.
- NotificationRule.
- PendingTransaction.
- SyncMetadata.

Puedes reorganizar estas entidades si existe una razón técnica.

## Requisitos del modelo

Incluye:

- Identificadores únicos.
- Claves foráneas.
- Restricciones de integridad.
- Índices.
- Fechas de creación y modificación.
- Versionado.
- Estrategia de migraciones.

Define claramente cómo se calculan los saldos y las posiciones.

Evita almacenar simultáneamente valores derivados independientes que puedan desincronizarse.

Diseña la base de datos para soportar ampliaciones sin destruir los datos existentes.

---

# 23. SEGURIDAD

Implementa medidas proporcionadas al tratamiento de información financiera.

Considera:

- Android Keystore.
- Cifrado de información sensible.
- Almacenamiento seguro de credenciales.
- HTTPS para comunicaciones.
- Validación de entradas.
- Protección de archivos exportados.
- Restricción de registros con datos sensibles.
- Seguridad de la sincronización.
- Control de permisos.
- Bloqueo biométrico opcional.

No solicites permisos de Android que no sean necesarios.

No registres números completos de tarjetas, contraseñas bancarias ni códigos de autenticación.

No implementes conexión directa a cuentas bancarias mediante técnicas de extracción de credenciales.

Si en el futuro se incorpora open banking, deberá utilizar proveedores autorizados y mecanismos de consentimiento apropiados.

---

# 24. NOTIFICACIONES Y ALERTAS

Implementa notificaciones locales para:

- Presupuestos próximos al límite.
- Presupuestos superados.
- Movimientos recurrentes pendientes.
- Propuestas de gastos detectados.
- Objetivos financieros.

Respeta los permisos de notificación de Android.

Permite activar y desactivar cada tipo de alerta.

No envíes notificaciones excesivas ni dupliques avisos.

---

# 25. PLAN DE DESARROLLO

Organiza el trabajo en fases verificables.

## FASE 0 — Análisis del entorno

Antes de crear archivos:

1. Inspecciona el directorio actual.
2. Comprueba si existe un proyecto previo.
3. Identifica el sistema operativo.
4. Comprueba las herramientas instaladas.
5. Comprueba Java, Gradle y Android SDK.
6. Comprueba el espacio disponible y las variables de entorno relevantes.

No sobrescribas proyectos existentes sin autorización.

## FASE 1 — Preparación del entorno Android

Si Android SDK no está instalado:

1. Identifica el procedimiento oficial apropiado para el sistema operativo.
2. Localiza las herramientas oficiales de Android.
3. Verifica las versiones y los requisitos.
4. Solicita autorización cuando sea necesaria.
5. Instala o configura los componentes necesarios.
6. Configura las rutas del SDK.
7. Comprueba que Gradle puede localizarlo.

Utiliza versiones compatibles y verificadas.

No inventes enlaces de descarga ni números de versión.

Si el entorno impide instalar el SDK, explica el bloqueo concreto y proporciona instrucciones reproducibles.

## FASE 2 — Arquitectura y proyecto base

Crea el proyecto Android.

Implementa:

- Configuración Gradle.
- Estructura de paquetes.
- Arquitectura.
- Navegación.
- Tema oscuro.
- Tema claro.
- Base de datos.
- Inyección de dependencias, si procede.
- Gestión de errores.

Compila el proyecto base antes de continuar.

## FASE 3 — MVP financiero

Implementa completamente:

- Cuentas.
- Ingresos.
- Gastos.
- Transferencias.
- Categorías.
- Presupuestos mensuales.
- Dashboard básico.
- Patrimonio basado en los activos registrados.
- Persistencia local.

Esta fase debe producir una aplicación realmente utilizable sin internet.

## FASE 4 — Inversiones básicas

Implementa:

- Carteras.
- Activos.
- Compras.
- Ventas.
- Posiciones.
- Precios manuales.
- Valoración.
- Rentabilidad básica.

La aplicación debe poder gestionar una cartera sin APIs externas.

## FASE 5 — Primer APK

Una vez que el MVP financiero y las inversiones básicas estén implementados:

1. Ejecuta las pruebas disponibles.
2. Corrige los errores.
3. Compila el proyecto.
4. Genera un APK de depuración instalable.
5. Verifica que el archivo existe.
6. Comunica su ruta exacta.

No esperes a completar las funcionalidades avanzadas para entregar el primer APK.

## FASE 6 — Automatización bancaria

Implementa:

- NotificationListenerService.
- Selección de aplicaciones autorizadas.
- Reglas de interpretación.
- Detección de duplicados.
- Propuestas pendientes.
- Confirmación de movimientos.

No declares compatibilidad bancaria universal.

## FASE 7 — Funciones financieras ampliadas

Implementa:

- Movimientos recurrentes.
- Dividendos.
- Multidivisa.
- Objetivos.
- Estadísticas avanzadas.
- Alertas.

## FASE 8 — Importación y copias de seguridad

Implementa:

- Importación CSV.
- Importación XLSX.
- Exportación.
- Copias de seguridad.
- Restauración.

## FASE 9 — Integraciones externas

Investiga e incorpora, cuando existan proveedores adecuados y credenciales disponibles:

- Cotizaciones.
- Tipos de cambio.
- Sincronización con Supabase.

Mantén alternativas manuales y offline.

## FASE 10 — Calidad y publicación

Realiza:

- Pruebas.
- Revisión de seguridad.
- Optimización.
- Compilación final.
- Generación de APK.
- Documentación.

---

# 26. ESTRATEGIA DE PRUEBAS

Implementa pruebas automatizadas para las reglas financieras.

## Pruebas prioritarias

Comprueba que:

1. Un ingreso aumenta el saldo.
2. Un gasto disminuye el saldo.
3. Una transferencia conserva el patrimonio global cuando no hay comisiones ni efectos de conversión.
4. Una transferencia no se contabiliza como gasto.
5. Un presupuesto calcula correctamente el consumo.
6. Una compra de inversión actualiza la posición.
7. Una venta reduce correctamente la posición.
8. Los dividendos se contabilizan sin duplicaciones.
9. Las conversiones monetarias respetan la precisión.
10. Una notificación duplicada no crea dos gastos.
11. Una importación duplicada no genera movimientos adicionales.
12. Una restauración recupera correctamente los datos.
13. La aplicación funciona sin internet.
14. La sincronización no duplica operaciones.

Incluye pruebas de casos límite:

- Importes negativos.
- Divisiones por cero.
- Activos sin cotización.
- Tipos de cambio inexistentes.
- Fechas inválidas.
- Bases de datos vacías.
- Interrupciones de sincronización.

Ejecuta las pruebas disponibles y corrige los errores detectados.

No afirmes haber ejecutado pruebas que no se hayan ejecutado realmente.

---

# 27. GENERACIÓN DEL APK

**Este requisito es obligatorio y prioritario.**

Quiero obtener un APK instalable de Mi Patrimonio.

Una vez que el MVP esté implementado:

1. Comprueba que el proyecto compila.
2. Ejecuta las pruebas disponibles.
3. Corrige los errores de compilación.
4. Genera un APK de depuración instalable.
5. Verifica que el archivo existe.
6. Indica su ruta exacta.
7. Indica su tamaño.
8. Calcula su hash SHA-256 si el entorno lo permite.

Si utilizas Gradle, emplea la tarea de compilación apropiada para el proyecto.

No te limites a mostrar el comando: ejecútalo cuando el entorno lo permita.

## APK de distribución

Prepara también la configuración para generar un APK de distribución firmado.

No inventes contraseñas ni claves de firma.

No incluyas claves privadas en el repositorio.

Si se requiere una clave de firma que todavía no existe, explica cómo crearla de forma segura y solicita los datos o permisos necesarios.

Distingue claramente entre:

- APK de depuración.
- APK de distribución firmado.

No afirmes que un APK de depuración equivale a una versión lista para publicar.

---

# 28. DOCUMENTACIÓN DEL PROYECTO

Genera documentación útil y actualizada.

Como mínimo:

## README.md

Debe explicar:

- Descripción.
- Funcionalidades implementadas.
- Requisitos.
- Instalación.
- Compilación.
- Generación de APK.
- Configuración de APIs.
- Configuración de Supabase.
- Limitaciones conocidas.

## ARCHITECTURE.md

Debe describir la arquitectura y las decisiones técnicas.

## ROADMAP.md

Debe reflejar las fases pendientes y completadas.

Incluye también las migraciones de base de datos y las instrucciones de restauración.

No incluyas credenciales reales en la documentación.

---

# 30. CRITERIOS DE ACEPTACIÓN DEL MVP

El MVP estará terminado cuando pueda:

- Instalarse en un dispositivo Android compatible.
- Abrirse sin errores conocidos que impidan su uso.
- Funcionar sin conexión a internet.
- Crear cuentas.
- Registrar ingresos y gastos.
- Transferir dinero entre cuentas.
- Crear categorías.
- Configurar presupuestos.
- Mostrar saldos correctos.
- Registrar inversiones manualmente.
- Mostrar el valor de una cartera utilizando precios manuales.
- Calcular el patrimonio a partir de los activos registrados.
- Mostrar un dashboard con información real.
- Conservar los datos después de cerrar la aplicación.
- Ejecutar correctamente las pruebas financieras esenciales.
- Generar un APK verificable.

Las funcionalidades posteriores no deben bloquear la entrega de este primer APK.

---
