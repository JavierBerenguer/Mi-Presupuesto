# Plan de pruebas manuales — Mi Patrimonio

Solo lo que **te toca probar a ti**: lo que necesita tu móvil, tus notificaciones reales o tu opinión. Lo mantiene Claude. Marca `[x]` lo que funcione. Si algo falla, escribe debajo **qué hiciste, qué esperabas y qué pasó** (con una captura si puedes).

**Versiones:**
- **App:** v1.23.0 (https://github.com/JavierBerenguer/Mi-Presupuesto/releases/tag/v1.23.0). La última verificada es la v1.20.1.
- **Web:** la de `D:\XX_Claude\App - Rea - Rumbo\rumbo-main`. Ciérrala y ábrela con `Iniciar.bat`.
- **Antes de empezar:** abre la web una vez con conexión y luego sincroniza el móvil. Las carteras las publica la web.

*Revisado el 24/12: se quitó lo ya probado, lo que cambió de sitio o de aspecto, y lo que ya comprueban las pruebas automáticas en cada cambio (cálculos, importar dos veces lo mismo, formularios, sin conexión). Entre paréntesis, el apartado antiguo.*

---

## 1. App: aspecto nuevo — empieza por aquí
**Inicio e Inversiones** (AG, AI)
- [ ] 1.1. Recorre **Inicio** e **Inversiones** en claro y en oscuro: todo se lee bien y las cifras son las de antes.
- [ ] 1.2. En los gráficos, pulsa y arrastra: sale el importe de cada fecha.
- [ ] 1.3. **Inversiones:** elige Todas, Trade Republic, Neverless y Equito. Cambian el valor, la curva, la composición y las posiciones, con las mismas cifras que la web.
- [ ] 1.4. **Composición:** cuadrados y anillo, Productos y Tipos. Al pulsar un cuadrado salen su importe y su porcentaje.
- [ ] 1.5. **Posiciones:** exporta y abre el archivo en Excel.
- [ ] 1.6. Pulsa el **ojo** en Inicio: no queda ningún importe a la vista en ninguna pantalla.
- [ ] 1.7. Con la letra del teléfono en grande, ninguna cifra ni pestaña sale cortada.

**Presupuestos** (AF, AH)
- [ ] 1.8. Un presupuesto con un gasto y un ingreso en el mes (por ejemplo, estudios): lo gastado es la diferencia, y es la misma cifra en la lista, en el detalle y en la web.
- [ ] 1.9. Un presupuesto con solo **Inversiones › Compra** suma tus compras del mes.
- [ ] 1.10. Al elegir categorías, marca una principal entera, quita una subcategoría y busca otra. Con el teclado abierto, los botones se ven enteros.

**Importar** (V, AH)
- [ ] 1.11. **Importar Neverless** con un extracto nuevo: antes de guardar ves qué es nuevo y qué ya estaba. Al terminar, las unidades coinciden con las de la app de Neverless.
- [ ] 1.12. **Importar Trade Republic** con un extracto nuevo: lo mismo.

**Números** (nuevo en la 1.23.0)
- [ ] 1.13. En cualquier pantalla, los importes salen como «1 234.56 €».
- [ ] 1.14. Edita un apunte sin cambiar el importe: sigue igual. Escribe «12.5» en uno y «12,5» en otro: los dos valen 12.50 €.
- [ ] 1.15. **Private equity:** al anotar una compra o una venta de Apollo o EQT, la app te pide las unidades.
- [ ] 1.16. En **Inicio**, el aviso de notificaciones solo sale si hay estructuras o comercios sin definir.

## 2. App: notificaciones reales
*Se prueban solas con el uso: marca cada una cuando te toque.*
- [ ] 2.1. **Comercio nuevo** (E4): el aviso ofrece «Seguir usando la regla general»; al pulsarlo desaparece y el comercio ya no sale en Comercios nuevos.
- [ ] 2.2. **Cambiar una regla** (E5): los apuntes de hoy de ese comercio cambian; los de otros días y lo que hayas retocado a mano, no.
- [ ] 2.3. **Redondeo de TR** (E6, E7): tras un pago con tarjeta, Cuentas muestra el «Redondeo pendiente» correcto; cuando llega la inversión del redondeo, vuelve a 0.
- [ ] 2.4. **Dividendo** (Q): se registra lo recibido, no el importe por acción, también con otra empresa.
- [ ] 2.5. **Dividendo reinvertido** (R): crea el dividendo y la compra, y la liquidez de TR no cambia.
- [ ] 2.6. **Cuenta conjunta** (W): un pago con la tarjeta conjunta va a Conjunta y uno con la tuya, a tu cuenta.
- [ ] 2.7. **Compra desde notificación** (D4, D5): en la web sale con unidades estimadas. Con la sesión cerrada queda pendiente, y se crea al volver a entrar.

## 3. App: el resto
- [ ] 3.1. **Compra a mano** (C, L): Nuevo apunte › Inversión › Compra, con su cuenta. Baja el saldo y aparece en la web. Edítala y bórrala: todo vuelve a su sitio.
- [ ] 3.2. **Venta** (L11): «Todas» rellena las unidades que tenías ese día y no deja vender más.
- [ ] 3.3. **Conjunta al 50 %** (X): en Cuentas ves el saldo real y tu parte; Inicio y los gastos cuentan solo tu mitad. La web dice lo mismo.
- [ ] 3.4. **Cuentas visibles** (AA): elegir cuentas en Apuntes cambia la lista, no el saldo de la tarjeta verde, y se conserva al cerrar la app.
- [ ] 3.5. **Archivar una cuenta con saldo** (AC1): avisa del importe y deja de contar en el patrimonio.
- [ ] 3.6. **Estructuras** (S): buscar, abrir una, cambiar una regla y volver atrás.
- [ ] 3.7. **Copia en la nube** (Y, Z): envía una y comprueba la fecha. Con «Restaurar desde la nube» llega a la vista previa; puedes cancelar ahí.

## 4. Web
**Cartera y aspecto nuevo** (AE13 a AE19)
- [ ] 4.1. Recorre la web en claro y en oscuro: todo se lee bien y las cifras son las de antes.
- [ ] 4.2. **Cartera:** Todas, Trade Republic, Neverless y Equito. Las tres suman lo de Todas.
- [ ] 4.3. **Cartera › Comparar:** tu rentabilidad junto a la del MSCI World en varios periodos.
- [ ] 4.4. **Cartera › Posiciones:** ordena, busca, exporta y abre el archivo en Excel. Abre un producto y pulsa **atrás**: vuelves a la lista como estaba.
- [ ] 4.5. Abre la web en el móvil: nada se sale de la pantalla.

**Día a día** (AE1 a AE12)
- [ ] 4.6. **Resumen del mes**, en un mes cerrado: Ingresos, Gastos y Ahorro son los del móvil.
- [ ] 4.7. **Categorías y Presupuestos:** crea o cambia uno. Tras sincronizar, el móvil enseña lo mismo.
- [ ] 4.8. Abre un presupuesto en la web, cámbialo en el móvil y sincroniza. Al guardar en la web avisa y no pisa lo del móvil.
- [ ] 4.9. **Categorías:** elige una en la lista y otra en la gráfica, y abre sus apuntes.
- [ ] 4.10. **Apuntes:** cambia uno en la web (título, categoría o importe). Tras sincronizar, el móvil lo enseña cambiado.

**Patrimonio e Inversiones** (nuevo del 24/12)
- [ ] 4.11. **Resumen › Evolución del patrimonio:** pasa por todas las opciones. Los selectores no se mueven y el texto sale debajo.
- [ ] 4.12. **Fondo de emergencia:** al cambiarlo por meses, elige tu gasto medio «Sin invertir» o «Invirtiendo» y se rellena solo.
- [ ] 4.13. **Composición y reparto:** elige cartera, región, país y sector; pulsa un cuadrado y mira qué productos lo forman. Mueve la próxima aportación y comprueba que el consejo te cuadra.
- [ ] 4.14. **Private equity:** cambia el tipo de Apollo y EQT, y anota en Rendimientos los porcentajes mensuales de Trade Republic. El valor queda como el de su app.
- [ ] 4.15. **Números:** los importes salen como «1 234.56 €», y «1.5» y «1,5» se entienden igual al escribir.
- [ ] 4.16. **Alquiler periódico** (Inmuebles, deudas y otros, botón en la tarjeta del inmueble): pon importe, día 1, desde y cuenta, y mira los meses antes de guardar: los ya anotados salen como «Se salta». Después **borra la orden permanente en la app**.
- [ ] 4.17. El primer día que abras la web en enero, el alquiler de enero está anotado una sola vez en la web y en el móvil.

---

## Resultados y problemas encontrados
*(Escribe aquí lo que falle; Claude lo convierte en fichas de corrección. Lo ya corregido se quita.)*
