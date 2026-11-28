0.4.3:
* Add support for configuring and switching between multiple pyLoad servers
* Add QR code scanning to import server connection details
* Add Click'N'Load destination selection and quick-select options for multiple servers
* Add per-server SSL certificate validation settings
* Add support for ReCaptcha, Turnstile, and HCaptcha challenges
* Add search for packages, files, and remote settings
* Add drag-and-drop reordering for packages and files
* Add package password editing
* Add preferences to keep the screen on and control package-name wrapping
* Add exit confirmation and reorganize settings and menus
* Improve navigation, settings organization, and UI styling
* Improve captcha loading and submission, search behavior, and stability

0.4.2:
* Update for pyload-ng, replace Thrift client with REST client by @Sab44 in https://github.com/pyload/pyload-android/pull/43
* Requires pyLoad v0.5.x designed for Android 15, works with Android 5.0 or above
* Restore exceptions handling by @GammaC0de in https://github.com/pyload/pyload-android/pull/44
* Upgrade to Java 17 and Gradle 8.13 set targetSdkVersion to 35 by @GammaC0de in https://github.com/pyload/pyload-android/pull/46
* Update Android compatibility and modernize the UI by applying consistent theming, button styles, and colors across all layouts
* Add option to choose between Dark / Light themes
* Add support for server path prefix
* Create Click'N'Load listener service

0.3.8:
* Works with Android 4.2 again
* Translation for spanish, polish, dutch, russian, portuguese, greek, turkish, serbian, hebrew
* Fix Android theme issues
* Properly ask for external storage permissions when browsing for a container

0.3.7:
* Works with pyLoad v0.4.20
* Android 6 minimum

0.3.6:
* Updated translations

0.3.5:
* Translation for arabic, hungarian, japanese, vietnamese
* Updated translation for german, french, italian
* Fix FileChooser

0.3.4:
* Translations for german, italian and french
* Accepts multiple urls

0.3.3:
* Added Restart failed button
* Disabled suggestions for captcha input
* Show correct order of packages and files

0.3.2:
* More detailed error messages, when no connection can be established
* Fixed refreshing of remote settings
* Fixed reported crashes

0.3.1:
* fixed captcha inputs

0.3.0:
* Updated design to Holo theme
* ActionBar for Android ICS and above
* Allow to send links to pyLoad app
* Improved performance, reduced footprint
