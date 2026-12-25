# Plan de pruebas manuales — Mi Patrimonio

Solo lo que **te toca probar a ti**: lo que necesita tu móvil, tus notificaciones reales o tu opinión. Lo mantiene Claude. Marca `[x]` lo que funcione. Si algo falla, escribe debajo **qué hiciste, qué esperabas y qué pasó** (con una captura si puedes).

**Versiones:**
- **App:** v1.25.0 (https://github.com/JavierBerenguer/Mi-Presupuesto/releases/tag/v1.25.0). La última verificada es la v1.20.1.
- **Web:** la de `D:\XX_Claude\App - Rea - Rumbo\rumbo-main`. Cierra la que tengas abierta y haz doble clic en `Crear acceso directo.bat`: desde entonces la abres con el icono «Mi Patrimonio» del Escritorio.
- **Antes de empezar:** instala la app, sincroniza, abre la web una vez con conexión y vuelve a sincronizar el móvil. Las carteras y la comparación las publica la web.

*Revisado el 24/12: se quitó lo ya probado, lo que cambió de sitio o de aspecto, y lo que ya comprueban las pruebas automáticas en cada cambio (cálculos, importar dos veces lo mismo, formularios, sin conexión). Entre paréntesis, el apartado antiguo.*

---

## 1. App: aspecto nuevo — empieza por aquí
**Inicio e Inversiones** (AG, AI)
- [ ] 1.1. Recorre **Inicio** e **Inversiones** en claro y en oscuro: todo se lee bien y las cifras son las de antes.
- [ ] 1.2. **Inversiones:** elige Todas, Trade Republic, Neverless y Equito. Cambian el valor, la curva, la composición y las posiciones, con las mismas cifras que la web.
- [ ] 1.3. **Composición:** cuadrados y anillo, Productos y Tipos. Al pulsar un cuadrado salen su importe y su porcentaje.
- [ ] 1.4. **Posiciones:** exporta y abre el archivo en Excel.
- [ ] 1.5. Pulsa el **ojo** en Inicio: no queda ningún importe a la vista en ninguna pantalla.
- [ ] 1.6. **Rentabilidad** (nuevo en la 1.24.0): en Inversiones, junto a «Valor», elige varios índices a la vez, en Todas y en cada cartera. Los porcentajes son los de Comparar en la web con el mismo periodo.
- [ ] 1.7. La ganancia de Inversiones «desde el inicio» es la misma que la de Inicio y la de la web.
- [ ] 1.8. Con el ojo activado, Rentabilidad enseña solo porcentajes.
- [ ] 1.9. Con la letra del teléfono en grande, ninguna cifra ni pestaña sale cortada.
- [ ] 1.19. **Periodos** (nuevo en la 1.25.0): Inversiones tiene 1S, 1M, 3M, 6M, Año, 1A y Máx, en Valor y en Rentabilidad.

**Presupuestos** (AF, AH)
- [ ] 1.10. Un presupuesto con un gasto y un ingreso en el mes (por ejemplo, estudios): lo gastado es la diferencia, y es la misma cifra en la lista, en el detalle y en la web.
- [ ] 1.11. Un presupuesto con solo **Inversiones › Compra** suma tus compras del mes.
- [ ] 1.12. Al elegir categorías, marca una principal entera, quita una subcategoría y busca otra. Con el teclado abierto, los botones se ven enteros.

**Importar** (V, AH)
- [ ] 1.13. **Importar Neverless** con un extracto nuevo: antes de guardar ves qué es nuevo y qué ya estaba. Al terminar, las unidades coinciden con las de la app de Neverless.
- [ ] 1.14. **Importar Trade Republic** con un extracto nuevo: lo mismo. Los importes con coma del extracto entran bien.

**Números**
- [ ] 1.15. En cualquier pantalla, los importes salen como «1 234.56 €».
- [ ] 1.20. **Proveedores de datos** (sin publicar aún): al actualizar la app sigues con la sesión abierta. En Más › Ajustes › Proveedores de datos sale la clave que pusiste en la web, y un cambio en un lado se ve en el otro.
- [ ] 1.17. **Private equity:** al anotar una compra o una venta de Apollo o EQT, la app te pide las unidades.
- [ ] 1.18. En **Inicio**, el aviso de notificaciones solo sale si hay estructuras o comercios sin definir.

## 2. App: notificaciones reales
*Se prueban solas con el uso: marca cada una cuando te toque.*
- [ ] 2.1. **Comercio nuevo** (E4): el aviso ofrece «Seguir usando la regla general»; al pulsarlo desaparece y el comercio ya no sale en Comercios nuevos.
- [ ] 2.2. **Cambiar una regla** (E5): los apuntes de hoy de ese comercio cambian; los de otros días y lo que hayas retocado a mano, no.
- [ ] 2.3. **Redondeo de TR** (E6, E7): tras un pago con tarjeta, Cuentas muestra el «Redondeo pendiente» correcto; cuando llega la inversión del redondeo, vuelve a 0.
- [ ] 2.4. **Efectivo de TR**: con redondeo pendiente, la app, la web y Trade Republic dicen lo mismo (el 24/12, 1 424.53 €).
- [ ] 2.5. **Dividendo** (Q): se registra lo recibido, no el importe por acción, también con otra empresa.
- [ ] 2.6. **Dividendo reinvertido** (R): crea el dividendo y la compra, y la liquidez de TR no cambia.
- [ ] 2.7. **Cuenta conjunta** (W): un pago con la tarjeta conjunta va a Conjunta y uno con la tuya, a tu cuenta.
- [ ] 2.8. **Compra desde notificación** (D4, D5): en la web sale con unidades estimadas. Con la sesión cerrada queda pendiente, y se crea al volver a entrar.

## 3. App: el resto
- [ ] 3.1. **Compra a mano** (C, L): Nuevo apunte › Inversión › Compra, con su cuenta. Baja el saldo y aparece en la web. Edítala y bórrala: todo vuelve a su sitio.
- [ ] 3.2. **Venta** (L11): «Todas» rellena las unidades que tenías ese día y no deja vender más.
- [ ] 3.3. **Conjunta al 50 %** (X): en Cuentas ves el saldo real y tu parte; Inicio y los gastos cuentan solo tu mitad. La web dice lo mismo.
- [ ] 3.4. **Cuentas visibles** (AA): elegir cuentas en Apuntes cambia la lista, no el saldo de la tarjeta verde, y se conserva al cerrar la app.
- [ ] 3.5. **Archivar una cuenta con saldo** (AC1): avisa del importe y deja de contar en el patrimonio.
- [ ] 3.6. **Estructuras** (S): buscar, abrir una, cambiar una regla y volver atrás.
- [ ] 3.7. **Copia en la nube** (Y, Z): envía una y comprueba la fecha. Con «Restaurar desde la nube» llega a la vista previa; puedes cancelar ahí.

## 4. Web
Lo demás lo pasa Claude con un guion y una copia de tus datos, sin tocar los de verdad: 20 puntos bien el 25/12.

- [ ] 4.7. **Ventana propia:** con ella abierta, otro doble clic en el icono la trae al frente. Ciérrala y ábrela: conserva el tamaño.
- [ ] 4.12. **De la web al móvil:** cambia en la web un apunte y un presupuesto. Tras sincronizar, el móvil los enseña cambiados.
- [ ] 4.16. **Private equity:** cambia el tipo de Apollo y EQT, y anota en Rendimientos los porcentajes mensuales de Trade Republic. El valor queda como el de su app.
- [ ] 4.20. **Ajustes › Proveedores** (sin publicar aún): regístrate gratis en EODHD, pon la clave en «Añadir proveedor» y comprueba que sale «Funciona».
- [ ] 4.19. El primer día que abras la web en enero, el alquiler de enero está anotado una sola vez en la web y en el móvil.

---

## Resultados y problemas encontrados
*(Escribe aquí lo que falle; Claude lo convierte en fichas de corrección. Lo ya corregido se quita.)*
