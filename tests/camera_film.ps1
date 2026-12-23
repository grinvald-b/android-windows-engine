# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# What the camera sees in the tests "camera" of the app Checks: red and green above, blue and white below.
function New-CameraFilm([string]$Path) {
  $film = [IO.File]::Create($Path); $film.Write([Text.Encoding]::ASCII.GetBytes("NV12 640 480`n"))
  foreach ($half in (76, 150), (29, 255)) { $row = [byte[]](@($half[0]) * 320 + @($half[1]) * 320); foreach ($i in 1..240) { $film.Write($row) } }
  foreach ($half in ((85, 255), (44, 21)), ((255, 107), (128, 128))) { $row = [byte[]]($half[0] * 160 + $half[1] * 160); foreach ($i in 1..120) { $film.Write($row) } }
  $film.Close()
}
