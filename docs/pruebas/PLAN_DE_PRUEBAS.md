# Plan de pruebas manuales — Mi Patrimonio (móvil) + Rumbo (escritorio)

Este documento lo mantiene Claude y solo recoge lo que **queda por probar**: lo ya probado se quita. Marca `[x]` lo que funcione. Si algo falla, escribe debajo **qué hiciste, qué esperabas y qué pasó** (con una captura si puedes).

**Versiones actuales:**
- **App:** v1.22.0, versión de prueba (https://github.com/JavierBerenguer/Mi-Presupuesto/releases/tag/v1.22.0), aún sin fusionar en `main`. La última verificada es la v1.20.1.
- **Web:** `main`, ya puesta en `D:\XX_Claude\App - Rea - Rumbo\rumbo-main`. Ciérrala y ábrela con `Iniciar.bat`.
- **Por dónde empezar:** AG, AH y AI (aspecto nuevo de la app) y AE13 a AE19 (aspecto nuevo de la web).

*El 02/11 Claude y Codex pasaron lo que no escribe en la nube (informes T-113 del escritorio y T-114 del móvil) y se quitó lo comprobado. Lo que queda escribe en la nube, necesita notificaciones reales de TR o tus datos reales en el móvil.*

---

## A. Rumbo en modo nube (escritorio)
- [ ] A4. *(opcional)* **Sin internet**, Rumbo abre en **solo lectura** con un aviso, y al guardar dice «Sin conexión con la nube». Si Supabase *rechaza* un cambio, el mensaje dice el motivo: «La nube ha rechazado los cambios (…)».

## C. Inversiones y liquidez
- [ ] C4. **Compra desde el móvil:** Inversiones › **+**. Elige producto, importe, sin unidades y la cuenta de liquidez.
  - Aparece en el detalle y como apunte de la cuenta, que baja.
  - En Rumbo aparece con **unidades estimadas**.
- [ ] C5. Edita y borra esa compra desde el móvil. El saldo vuelve a su valor y en Rumbo desaparece.

## D. Compras desde notificaciones (v1.3.0)
*Requisito:* sesión iniciada en Sincronización y al menos un producto creado en Rumbo.
- [ ] D1. Cuando llegue una notificación de compra (por ejemplo, de un plan de ahorro de TR), ve a Automatización › Pendientes › **Enseñar**. En **Destino** elige **Compra de inversión** y el **producto**. La vista previa dice «Se registrará una compra de X € en <producto>».
- [ ] D2. Al guardar se crea la compra en Inversiones y, si la app tiene una cuenta EUR asociada, también el apunte de liquidez.
- [ ] D3. La siguiente notificación igual crea la compra sola.
- [ ] D4. En Rumbo aparece con **unidades estimadas**.
- [ ] D5. *(caso límite)* Con la sesión cerrada, la notificación queda pendiente. Al volver a entrar y sincronizar, se crea la compra.

## E. Notificaciones y redondeo
- [ ] E4. *(v1.9.0)* Con un pago en un **comercio nuevo**, el aviso dice «Nuevo comercio: <comercio>» y «Regla general: <estructura>».
  - El botón **«Seguir usando la regla general»** guarda la regla sin abrir la app: el aviso desaparece y el comercio ya no sale en Automatización › Comercios nuevos.
  - Si tocas el aviso en lugar del botón, se abre Comercios nuevos como antes.
- [ ] E5. *(v1.9.1)* **Cambiar una regla actualiza los apuntes de hoy:** con dos pagos de hoy en el mismo comercio, creados con la regla general, crea o edita su regla y cambia el título o la categoría.
  - Los dos apuntes de hoy cambian.
  - Los de días anteriores y los de otros comercios no cambian.
  - Si antes retocaste a mano un campo de alguno de esos apuntes, ese campo se queda como lo dejaste.
- [ ] E6. *(v1.10.0)* **Redondeo de Trade Republic:**
  - **Configuración:** en la cuenta TR, «Redondeo de la tarjeta» = x2. En la estructura de tus pagos con tarjeta de TR, marca «Genera redondeo».
  - **Tras un pago con tarjeta de 17,80 €:**
    - Cuentas muestra «Redondeo pendiente: −0,40 €» y el saldo baja 0,40 €;
    - también lo reflejan el «Saldo actual» de Apuntes y el Efectivo de Inicio;
    - las estadísticas y los presupuestos no cambian;
    - en el escritorio, el saldo de TR no baja.
  - **Cuando llegue la notificación de TR de la inversión del redondeo:** enséñala con destino «Compra de inversión» y marca «Es la inversión del redondeo».
    - Se registra la compra.
    - El pendiente vuelve a 0 (solo quedan los pagos posteriores).
    - La cuenta muestra «Último redondeo: estimado X €, real Y €».
- [ ] E7. *(09/11, pendiente de versión)* **Redondeo con importes exactos:** un pago de euros exactos ya suma un euro entero por el multiplicador (11,00 € con x2 → 2,00 €).
  - Con los datos actuales, Cuentas y el Efectivo de Inicio muestran «Redondeo pendiente: −8,88 €» (antes −2,88 €), igual que la app de TR.

## G. Inicio
- [ ] G3. *(v1.12.3)* **Operativa del mes:** en un mes con más gastos que ingresos, el **Ahorro** sale en negativo (con «−»). Con ingresos y gastos normales, ya se comprobó en el emulador que todo coincide con Apuntes.

## H. Panel completo de Rumbo en Inversiones
- [ ] H5. Un enlace externo del panel se abre en el navegador, no dentro de la app.

## L. Operaciones de inversión integradas (v1.11.0, fichas T-097 a T-104)
**Categorías (T-097)**
- [ ] L2. **Apuntes › Filtros › Categoría › Inversiones:** salen las operaciones de inversión (compras, dividendos…) junto a los apuntes de Inversiones. Con «Dividendo», solo los dividendos.
- [ ] L3. Al buscar «Dividendo» en Apuntes salen los dividendos. Su icono y su color son los de la categoría.

**Totales e Inicio (T-098)**
- [ ] L6. Un dividendo con cuenta suma en ingresos y una comisión con cuenta, en gastos. Una compra no cambia ni ingresos ni gastos.
- [ ] L7. La tarjeta del mes en **Inicio** muestra por separado «Invertido» para compras, «Retirado» para ventas y «Rendimientos» para dividendos ejecutados. Omite las líneas con importe cero. El saldo de la cuenta es el mismo de antes.
- [ ] L8. Un presupuesto de Inversiones › Comisión cuenta las comisiones de inversión.

**Crear y editar desde el móvil (T-099)**
- [ ] L9. **Apuntes › Nuevo apunte:** hay una cuarta pestaña, **«Inversión»**, y debajo Compra · Venta · Dividendo · Comisión. Sin cuenta de liquidez no deja guardar.
- [ ] L10. **Equito:** registra en el móvil un dividendo de «Equito (Real Estate)» en «Equito Cash». Comprueba que:
  - sube el saldo de Equito Cash;
  - sale en Movimientos;
  - en el escritorio aparece en **Mis datos › Movimientos** al recargar la página (más de 30 s después).
- [ ] L11. **Venta:** «Todas» rellena las unidades que tenías ese día. Si pones más, no deja guardar y explica cuántas tenías.
- [ ] L12. Edita en el móvil un movimiento creado en el escritorio (por ejemplo, la nota): el cambio llega al escritorio y el movimiento sigue siendo «del escritorio».
- [ ] L13. Borra un movimiento de inversión desde la lista de Movimientos: pide confirmación y desaparece también del escritorio.

**Órdenes permanentes (T-100)**
- [ ] L14. Crea una orden de **dividendo** mensual (por ejemplo, el alquiler de Equito) con fecha de inicio pasada. Se crean las ocurrencias pasadas, **ninguna futura**, y llegan al escritorio.
- [ ] L15. Edita el importe de la orden: los movimientos ya creados no cambian. Borra la orden: tampoco desaparecen.

**Retenciones (T-101 y T-102)**
- [ ] L18. **Móvil:** ese movimiento muestra «bruto 150 € · retención 30 €» y suma 120 al saldo. Quita la retención desde el móvil: también se quita en el escritorio.

**Escritorio siempre al día (T-104)**
- [ ] L22. Cambia algo desde el móvil, espera más de 30 s y pulsa **F5** en el escritorio: aparece sin cerrar la app.

## O. Importar Neverless y cuenta de liquidez sin «Uso en app» (T-111 escritorio y T-112 app, 02/11)
*Hecho por Claude el 02/11:* se borraron con copia los movimientos de Neverless de la primera carga y se importó `2026-11-02 Neverless.csv`: 141 movimientos con la cuenta «Neverless cash» y 7 saldos de fin de mes (último: 0,09 € el 31/10). *Requisito:* cerrar y volver a abrir el escritorio para que cargue la versión nueva.
- [ ] O5. **Mis datos › Importar › Neverless:** vuelve a importar el mismo CSV. Sale «0 nuevos · 141 ya estaban» y no anota saldos.
- [ ] O6. Edita una compra importada (cambia la nota), borra un interés y vuelve a importar: la compra sigue como la dejaste y el interés vuelve.
- [ ] O7. **Editor de movimientos del escritorio:** «Neverless cash» aparece en «Cuenta de liquidez».
- [ ] O8. **App, con la versión que incluya T-112:** edita una compra de Neverless sin tocar la cuenta: se guarda y conserva «Neverless cash».
- [ ] O9. **App:** una compra nueva con la cuenta Neverless cash, con fecha posterior al 31/10, baja su saldo en la app y en el escritorio.

## P. Escritorio: guardar en «Mis datos» ya no recarga la página (02/11)
*Requisito:* pulsa F5 en el escritorio para cargar la versión nueva (no hace falta reiniciar).
- [ ] P2. **Mis datos › Cuentas** (incluido anotar un saldo): guardar no recarga la página. Productos y Saldos y valores ya se comprobaron.

## Q. Notificaciones con varios importes y dividendos (T-115, 04/11)
*Requisito:* **v1.12.4** y sesión de sincronización activa. Antes, borra la estructura de dividendos de TR que ya tenías y vuelve a enseñarla; deja vacío «Producto por defecto» y elige solo «Producto para este comercio o activo». Usa una notificación de dividendo de TR («… dividendo de 1,88 € por acción. Has recibido 0,01 €.»).
- [ ] Q1. **Enseñar:** los dos importes aparecen; el primero en rojo y el segundo con borde. Al pulsar «0,01 €» pasa a rojo y la vista previa muestra 0,01 €.
- [ ] Q2. **Destino › Dividendo:** se pueden elegir productos de la cartera y también de efectivo (no los de deuda). La vista previa dice «Se registrará un dividendo de 0,01 € en …».
- [ ] Q3. Guarda: en la cartera (app y escritorio) aparece un dividendo de 0,01 € del producto elegido, con la cuenta de liquidez asociada a la app del banco.
- [ ] Q4. Con el siguiente dividendo de otra empresa (otro importe por acción), la estructura lo reconoce y registra lo recibido, no el importe por acción.
- [ ] Q5. Las estructuras de compra que ya tenías siguen funcionando igual.

## R. Reinversión de dividendos (T-116, 04/11)
*Requisito:* **v1.12.5** y sesión de sincronización activa. La app actualiza su base de datos al abrirse (versión 24): comprueba que todo sigue en su sitio.
- [ ] R1. **Enseñar** con destino **Dividendo**: aparece la casilla «Reinvertir el dividendo» con su explicación. Con otro destino no aparece.
- [ ] R2. Con la casilla marcada, los selectores de producto no ofrecen productos de efectivo ni inmuebles. La vista previa dice «… y una compra del mismo importe (reinversión)».
- [ ] R3. Con el siguiente dividendo reinvertido de TR: en la cartera (app y escritorio) aparecen un **dividendo** y una **compra** del mismo importe, producto y fecha, con la cuenta de TR. La liquidez de TR no cambia y la compra sale con unidades estimadas en el escritorio.
- [ ] R4. **Estructuras** › editar una de dividendo: la casilla se puede marcar y desmarcar, y se conserva al guardar.

## S. Nuevo diseño de Estructuras (T-117, 04/11)
*Requisito:* **v1.12.6**. Revisa también que todo se lee bien en modo oscuro.
- [ ] S1. **Automatización › Estructuras**: buscador arriba; las estructuras salen agrupadas por el nombre de la app («Trade Republic», no `de.traderepublic…`), en tarjetas compactas con icono de destino, número de reglas e interruptor.
- [ ] S2. El buscador encuentra por nombre de estructura, por app y por el texto de una regla (p. ej. un comercio), sin importar mayúsculas ni acentos.
- [ ] S3. Al pulsar una estructura se abre su pantalla con las pestañas **Configuración** y **Reglas (N)**. La flecha atrás vuelve a la lista.
- [ ] S4. **Reglas**: buscador propio; al pulsar una regla se abre su edición; guardar, desactivar y borrar funcionan.
- [ ] S5. **Selector de productos** (Enseñar, Configurar regla y estructuras): buscador, pestañas «Frecuentes» y «Por tipo», y nunca ofrece productos no admitidos (p. ej. efectivo en una compra).
- [ ] S6. Destino y dirección se eligen con botones visibles, no con desplegables.
- [ ] S7. Borrar una estructura desde su pantalla vuelve a la lista de estructuras (no sale de Automatización).

## T. Escritorio: peor caída en porcentaje y en euros (T-118, 09/11)
*Requisito:* reinicia el escritorio con `Iniciar.bat`. Pestaña **Patrimonio**, fila de indicadores.
- [ ] T1. Hay dos paneles seguidos: **«Peor caída de la cartera (%)»** con **−43,92 %** en grande y «−51 €» en pequeño en la misma fila, y debajo «6 dic 2024 → 9 abr 2025»; y **«Peor caída de la cartera (€)»** con unos **−404 €** en grande, «−8,08 %» en pequeño al lado y debajo «6 oct 2026 → …» (las cifras en euros cambian con los precios del día).
- [ ] T2. Con la ventana ancha, las siete tarjetas caben en una fila y las dos de caída son algo más anchas. Al estrecharla, las cinco pequeñas quedan arriba y las dos caídas debajo, a media fila cada una. El contenido de todas va centrado en vertical, sin textos cortados, en modo claro y oscuro.
- [ ] T3. Deja visible solo **Uranium Energy** con los filtros: los dos paneles cambian y pasan a ser los de ese producto (hoy, los dos dan unos −67 % y −106 €, del 22 ene 2026 al 5 nov 2026).
- [ ] T4. Ayuda › «¿Cómo se calcula la peor caída?» explica los dos paneles.

## U. Escritorio: anotar valores de productos manuales en modo nube (T-121, 13/11)
*Requisito:* reinicia el escritorio con `Iniciar.bat`.
- [ ] U1. **Mis datos › Saldos y valores › Apollo › + Anotar:** fecha nueva (p. ej. 01/03/2026), valor y aportado. Se guarda sin el aviso «Las cuentas publicadas por el móvil son de solo lectura…» y aparece en la tabla y en la curva de Apollo.
- [ ] U2. «Anotar todos de una vez» con dos o más productos manuales también guarda sin el aviso.

## V. Importar Neverless en el móvil (T-158, app v1.22.0)
*Requisitos:* sesión de sincronización activa y conexión. Sustituye a «Enviar extracto de Neverless».
- [ ] V1. **Más › Importar Neverless** está donde antes ponía «Enviar extracto de Neverless», que ya no aparece.
- [ ] V2. Elige un archivo que no sea de Neverless (p. ej. el CSV de TR): dice «Este archivo no parece un extracto de Neverless» y no guarda nada.
- [ ] V3. Elige el extracto que ya importaste: sale «Operaciones nuevas: 0» y todas como ya registradas.
- [ ] V4. Elige un extracto más reciente: las operaciones y los saldos nuevos son los que esperas, y las unidades coinciden con la app de Neverless. Confirma.
- [ ] V5. Vuelve a elegir ese mismo archivo: no hay nada nuevo que guardar.
- [ ] V6. Sincroniza y abre la web: están las mismas operaciones, una sola vez, y el saldo de Neverless es el mismo. Al importar allí el mismo CSV salen 0 nuevas.
- [ ] V7. Sin conexión: explica que no se pudo consultar la nube y no guarda nada.

## W. Multicuenta en notificaciones: cuenta conjunta de Trade Republic (T-126, 09/12)
*Requisitos:* app **v1.14.0** (Room v25: la actualización conserva los datos); cuenta «Conjunta» creada con «Uso en app».
- [ ] W1. **Más › Notificaciones bancarias › Trade Republic:** aparece el interruptor **«Multicuenta»**, apagado. Con él apagado todo sigue igual que antes.
- [ ] W2. Enciéndelo › **Añadir cuenta:** texto clave «Javier & Juan», cuenta «Conjunta» › Guardar. Sale la fila «Javier & Juan → Conjunta». Repetir el mismo texto (o «javier &  juan») da error de texto repetido.
- [ ] W3. Paga con la tarjeta de la **cuenta conjunta** (notificación «Javier & Juan • Gastaste … en …»): el apunte va a **Conjunta**, con la misma estructura y regla de siempre (p. ej. Lidl).
- [ ] W4. Paga con tu **tarjeta personal** (notificación sin titular, «Gastaste … en …»): el apunte va a tu cuenta de TR de siempre.
- [ ] W5. Quita la fila o apaga el interruptor: la siguiente notificación de la conjunta va a la cuenta principal.
- [ ] W6. Haz una copia de seguridad y restáurala: el interruptor y la fila siguen ahí.

## X. Porcentaje de patrimonio de cada cuenta (T-127 app y T-128 escritorio, 10/12)
*Requisitos:* migración `20261210000000_parte_patrimonio.sql` aplicada en Supabase; app **v1.15.0**; escritorio reiniciado con `Iniciar.bat`.
- [ ] X1. **App › Cuentas › editar Conjunta:** campo «Porcentaje de patrimonio de la cuenta» (100 por defecto) con el aviso de que es retroactivo debajo. Pon 50 y guarda. «150», «-1» o «12,345» dan error.
- [ ] X2. En la lista de cuentas, la conjunta muestra su saldo real y debajo «Tu parte: 50 % (…)». Sus movimientos siguen con el importe completo.
- [ ] X3. **Inicio:** el patrimonio, el efectivo y la evolución bajan en la mitad del saldo de la conjunta (también en meses pasados). Un gasto de 80 € en la conjunta cuenta 40 € en «Gastos del mes», en gastos por categoría y en su presupuesto.
- [ ] X4. Pon la conjunta al 0 %: dice «No computa» y deja de sumar en patrimonio y gastos. Vuelve a 50 %.
- [ ] X5. **Escritorio › Cuentas:** la conjunta muestra el mismo 50 % (sincronizado) con «Tu parte…», y el campo con el aviso de retroactividad. El patrimonio del escritorio cuenta la mitad de su saldo, también en la evolución.
- [ ] X6. Cambia el porcentaje desde el escritorio (p. ej. 40) y sincroniza el móvil: la app lo recoge. Déjalo en 50.
- [ ] X7. El valor de «Inversión» que muestra el móvil no cambia al poner la conjunta al 100, 50 o 0 %.

## Y. Copia de seguridad en la nube (T-129, 18/12)
*Requisitos:* app **v1.16.1** (la v1.16.0 fallaba con «grupo de apuntes no válido») y sesión de sincronización iniciada. No hay que tocar Supabase ni el escritorio.
- [ ] Y1. **Más › Copias de seguridad › Crear copia:** aparece «Enviar copia a la nube» y debajo «No hay ninguna copia en la nube.». «Restaurar desde la nube» está desactivado.
- [ ] Y2. Envía una copia con una contraseña fuerte y distinta de la habitual: dice «Copia enviada a la nube y verificada: N registros.» y la línea muestra la fecha y hora de ahora.
- [ ] Y3. Envía otra: avisa de que sustituirá a la del <fecha>. «Cancelar» no cambia nada; «Sustituir» la reemplaza. En Supabase › Storage › `importaciones` › tu usuario solo hay un `copia-movil.mipatrimonio.b64`.
- [ ] Y4. **Restaurar desde la nube** con una contraseña incorrecta: da error y tus datos siguen igual.
- [ ] Y5. Con la contraseña correcta: muestra la fecha y los recuentos antes de sustituir nada. Puedes cancelar aquí. Si confirmas, haz antes una copia local.
- [ ] Y6. Sin conexión (modo avión): dice «Sin conexión…» y ofrece reintentar. «Crear copia cifrada» sigue funcionando.
- [ ] Y7. Reinicia el escritorio: la copia de la nube sigue ahí (el escritorio no la borra).

## Z. Grupos de apuntes y avisos visibles (T-130, 18/12)
*Requisitos:* app **v1.16.1**.
- [ ] Z1. **Crear copia cifrada** (local): al terminar sale la ventana «Copia creada y verificada: N registros.», sin error de grupos.
- [ ] Z2. **Seleccionar copia** y elige la que creaste con la v1.16.0: llega a la vista previa con los recuentos. Puedes cancelar ahí.
- [ ] Z3. Edita el título de un gasto agrupado bajo un ingreso: se guarda sin pedir que lo desagrupes. También puedes cambiarlo de gasto a ingreso.
- [ ] Z4. Restaura una copia con una contraseña incorrecta: el error sale en una **ventana** con «Aceptar» y no vuelve a salir al girar el móvil.
- [ ] Z5. Al crear o enviar una copia, el progreso («Creando copia…», «Enviando copia…») sale junto al botón.
- [ ] Z6. En modo avión, entra en Copias: no salta ninguna ventana, solo la línea «Sin conexión…». Al pulsar «Reintentar comprobación» sí sale.
- [ ] Z7. **Sincronización** en modo avión › Sincronizar: el error sale en una ventana.

## AA. Cuentas visibles en Apuntes (T-131, 19/12)
*Requisitos:* app **v1.17.0**.
- [ ] AA1. El botón central de Movimientos (antes una calculadora) abre «Cuentas visibles», con «Todas las cuentas» y tus cuentas. Ya no hay modos de cálculo.
- [ ] AA2. Desmarca «Todas», marca solo la común: la lista y el «Saldo del día» muestran solo lo suyo, el saldo de la tarjeta verde **no cambia** y el icono sale en color. Marca también Trade Republic: se ven las dos.
- [ ] AA3. Cambia las cuentas en la tarjeta verde: cambia el saldo principal, pero no la lista.
- [ ] AA4. Una transferencia de Trade Republic a la común se ve con cualquiera de las dos marcada.
- [ ] AA5. Cierra la app del todo y ábrela: la selección se conserva.
- [ ] AA6. Desmárcalo todo: sale «No hay movimientos de las cuentas elegidas.» y el botón «Mostrar todas las cuentas» lo recupera.
- [ ] AA7. En un mes pasado, la tarjeta muestra el saldo al cierre de ese mes, como antes.

---

## AC. Cuadre de cifras en el móvil (T-145)
*Requisito:* app **v1.21.0**.
- [ ] AC1. Archiva una cuenta en euros con saldo: aparece el aviso con el importe y desaparece de patrimonio, Cuentas y saldo de Movimientos. Su apunte histórico sigue en la lista.
- [ ] AC2. Abre un producto con valor y aportado desconocido: Inversiones y detalle muestran «Sin dato de aportado»; en el detalle, Aportado muestra «Sin dato».
- [ ] AC3. Registra una compra, una venta y un dividendo ejecutados en el mes. Inicio muestra Invertido, Retirado y Rendimientos por separado. Sin movimientos, no muestra esas líneas.
- [ ] AC4. En una cuenta con 50 % de patrimonio, comprueba que Rendimientos coincide con el dividendo ponderado que figura en Ingresos.

## AD. Nombres unificados (T-147)
*Requisito:* app **v1.21.0**.
- [ ] AD1. Comprobar que la pestaña principal muestra «Apuntes» y la pestaña de productos muestra «Inversiones».
- [ ] AD2. Comprobar que gastos e ingresos se presentan como apuntes, y compras, ventas, dividendos y comisiones de productos como operaciones; confirmar que los formularios dicen «Nuevo gasto», «Editar gasto», «Nuevo ingreso» y «Editar ingreso».
- [ ] AD3. Comprobar «Patrimonio total», «Liquidez disponible», «Órdenes permanentes», «Divisa» y «Unidades» en sus pantallas y mensajes.
- [ ] AD4. Con la letra del teléfono en grande, comprueba que «Inversiones» y «Apuntes» caben en la barra inferior.

## AE. Web: menú de tres áreas, Día a día y nombres (T-148, T-150, T-152 y T-153, 23/12)
*Requisito:* cierra la web y ábrela otra vez con `Iniciar.bat`, con conexión. «Mis datos» ya no existe: donde este plan diga **Mis datos › Movimientos**, ahora es **Inversiones › Operaciones**; **Saldos y valores** es **Patrimonio › Inmuebles, deudas y otros**; **Importar** y **Copias** están en **General**.
- [ ] AE1. Recorre el menú: encuentras todo lo que usabas y las cifras son las de antes.
- [ ] AE2. En **Inversiones › Operaciones** pulsa F5: sigue en Operaciones.
- [ ] AE3. **Día a día › Resumen del mes**, en un mes ya cerrado: Ingresos, Gastos y Ahorro son los del móvil.
- [ ] AE4. Crea un apunte en el móvil y sincroniza. En la web, pasado un minuto, vuelve a entrar en **Apuntes**: aparece.
- [ ] AE5. En **Apuntes**, busca una palabra y filtra por cuenta y por categoría. Abre un grupo: se ven sus apuntes.
- [ ] AE6. Crea un presupuesto en el móvil y sincroniza: sale en **Día a día › Presupuestos** con el mismo gastado que en la lista del móvil.
- [ ] AE7. **Día a día › Categorías**: crea una categoría y cambia el nombre y el color de otra. Tras sincronizar, el móvil enseña lo mismo.
- [ ] AE8. **Día a día › Presupuestos**: crea uno, cambia su límite, duplícalo y archívalo. Tras sincronizar, el móvil enseña lo mismo.
- [ ] AE9. Abre un presupuesto en la web, cámbialo en el móvil y sincroniza. Al guardar en la web avisa de que ha cambiado y no pisa lo del móvil.
- [ ] AE10. **Categorías**: cambia entre Gastos e Ingresos, elige una en la lista y otra en la gráfica, y abre sus apuntes. Las cifras son las de Resumen del mes.
- [ ] AE11. **Presupuestos › Movimientos incluidos**: cada uno sale con su icono y su categoría, y entre todos dan lo gastado.
- [ ] AE12. En **Apuntes** y en los formularios, los desplegables se abren todos igual y encuentras una categoría escribiendo parte del nombre.
- [ ] AE13. Recorre la web en claro y en oscuro (botón **Tema**): todo se lee bien y las cifras son las de antes.
- [ ] AE14. Abre la web en el móvil: nada se sale de la pantalla y los botones se pulsan sin dificultad.
- [ ] AE15. **Copias y exportar › Descargar la web**: el archivo se abre con los colores nuevos.
- [ ] AE16. **Inversiones › Cartera** (T-162): las pestañas son Todas, Trade Republic, Neverless y Equito. Al cambiar, cambian el valor, la curva, la composición y las posiciones; las tres suman lo de Todas.
- [ ] AE17. **Cartera › Comparar**: tu rentabilidad junto a la del MSCI World, con los puntos de diferencia, en varios periodos.
- [ ] AE18. **Cartera › Composición y Posiciones**: cuadrados y anillo, Productos y Tipos, ordenar, buscar y **Exportar** (el archivo se abre bien en Excel).
- [ ] AE19. Abre un producto y pulsa **atrás** en el navegador: vuelves a la lista tal como estaba. Desde el menú **⋮** puedes añadirle una operación o editarlo.

## AF. Presupuestos en neto y selector de categorías (T-154, app v1.22.0)

- [ ] AF1. Presupuesto de una categoría con un gasto y un ingreso en el mes (por ejemplo, estudios): lo gastado es el gasto menos el ingreso, y es la misma cifra en la lista, en el detalle y en la web.
- [ ] AF2. Presupuesto con solo **Inversiones › Compra**: suma tus compras del mes.
- [ ] AF3. En el detalle, «Movimientos incluidos» enseña el icono y la categoría de cada uno, del más reciente al más antiguo.
- [ ] AF4. Al elegir categorías, marca una principal entera, quita una subcategoría y busca otra. Con el teclado abierto, los botones quedan pegados a él, sin hueco.
- [ ] AF5. **Duplicar** abre el formulario con la copia; no se crea hasta que guardas.

## AG. Aspecto nuevo de la app: Inicio e Inversiones (T-160, app v1.22.0)

- [ ] AG1. Recorre **Inicio** e **Inversiones** en claro y en oscuro (Más › Ajustes): todo se lee bien y las cifras son las de antes.
- [ ] AG2. En los gráficos de evolución, pulsa y arrastra: sale el importe de cada fecha. El eje ya no empieza en cero, para que se note la evolución.
- [ ] AG3. **Inversiones › Composición:** cambia entre cuadrados y anillo, y entre Productos y Tipos. Al pulsar un cuadrado salen su importe y su porcentaje.
- [ ] AG4. Pulsa el **ojo** en Inicio: no queda ningún importe a la vista.
- [ ] AG5. Abre un formulario de apunte y uno de operación: los selectores (Gasto, Ingreso… y Compra, Venta…) se ven enteros y marcan la opción elegida.
- [ ] AG6. Con la letra del teléfono en grande, ninguna cifra sale cortada.

## AH. Aspecto nuevo de la app: Presupuestos e importar (T-161, app v1.22.0)

- [ ] AH1. **Presupuesto**, en claro y en oscuro: la lista y el detalle se leen bien, y lo gastado y el límite son los de antes.
- [ ] AH2. En el detalle, «Meses anteriores» enseña cada periodo, y con muchos movimientos **Ver más** los va añadiendo.
- [ ] AH3. **Importar Trade Republic** e **Importar Neverless**: antes de guardar ves cuántas operaciones son nuevas, cuáles ya estaban y cuáles se omiten y por qué.
- [ ] AH4. Con los importes ocultos (el **ojo** de Inicio), en esas pantallas tampoco sale ninguno.

## AI. Carteras, importar y exportar en Inversiones (T-163, app v1.22.0)
*Requisito:* abre antes la web nueva una vez, con conexión, y luego sincroniza el móvil: las carteras las publica la web.

- [ ] AI1. En **Inversiones** aparecen Todas, Trade Republic, Neverless y Equito. Al elegir una cambian el valor, la curva, la TIR, la composición y las posiciones, con las mismas cifras que la web.
- [ ] AI2. Cada producto tiene el mismo color en todas las pestañas.
- [ ] AI3. En **Posiciones**, el botón de importar abre Trade Republic o Neverless.
- [ ] AI4. En **Posiciones**, el de exportar guarda un archivo con lo que estás viendo; se abre bien en Excel.

## Resultados y problemas encontrados
*(Escribe aquí lo que falle; Claude lo convierte en fichas de corrección. Lo ya corregido se quita.)*
