Option Explicit

Dim fso, shell, repoDir, psScript, cmd
Set fso = CreateObject("Scripting.FileSystemObject")
Set shell = CreateObject("WScript.Shell")

repoDir = fso.GetParentFolderName(WScript.ScriptFullName)
psScript = fso.BuildPath(repoDir, "pc-sender\launcher\launch-pc-sender.ps1")

If Not fso.FileExists(psScript) Then
    MsgBox "Launcher script not found: " & psScript, 16, "GemGemGen PC Sender"
    WScript.Quit 1
End If

cmd = "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File """ & psScript & """"
shell.Run cmd, 0, False
