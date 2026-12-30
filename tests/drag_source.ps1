# Copyright 2026 The android-windows-engine authors
# SPDX-License-Identifier: Apache-2.0
#
# Another program of Windows, from which something can be dragged: files (the upper half of its window) or words (the lower).
#   drag_source.ps1 <file> [<file>...]
Add-Type -AssemblyName System.Windows.Forms, System.Drawing
$form = [Windows.Forms.Form]@{ Text = 'drag source'; StartPosition = 'Manual'; Location = '0,0'; Size = '260,300'; TopMost = $true; FormBorderStyle = 'None'; ShowInTaskbar = $false }
$files = [Collections.Specialized.StringCollection]::new(); $args | ForEach-Object { [void]$files.Add($_) }
$form.Add_MouseDown({
  $data = [Windows.Forms.DataObject]::new()
  if ($_.Y -lt 150) { $data.SetFileDropList($files) } else { $data.SetText('מילה של Windows', 'UnicodeText') }
  $done = $form.DoDragDrop($data, 'Copy, Move')
  [Console]::Out.WriteLine("DRAGGED $done"); [Console]::Out.Flush()
})
$form.Add_Shown({ [Console]::Out.WriteLine('READY'); [Console]::Out.Flush() })
[void]$form.ShowDialog()
