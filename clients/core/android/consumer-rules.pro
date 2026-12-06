# ML Kit (Google code scanner) creates its component registrars by reflection: without the constructors the scanner never opens.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
-keep class com.google.mlkit.**.*Registrar { <init>(); }
