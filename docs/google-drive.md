# Backups to Google Drive

A second destination, with its own number of backups kept, in a "wax-player backups" folder of your Drive. wax-player
asks only for `drive.file`: it sees the files it creates, nothing else. Google needs an API client of your own, made
once, free:

1. [console.cloud.google.com](https://console.cloud.google.com): create a project (any name).
2. **APIs & Services > Library**: enable the **Google Drive API**.
3. **Google Auth Platform** (OAuth consent screen): an app name and your address, audience **External**, then
   **Audience > Publish app**: an app left in "Testing" loses its access after 7 days.
4. **Clients > Create client**, type **TVs and Limited Input devices**: copy the **Client ID** and **Client secret**.
5. Settings > Backup > Google Drive: paste them, **Save**, then **Connect**. Enter the code it shows at
   `google.com/device` on any phone or computer (if Google says the app is not verified: it is your own, **Advanced**,
   then continue).

The secret and the access stay in `data/google-drive.json`, readable by wax-player only, never in a backup or the page.
**Disconnect** revokes the access; the backups stay in your Drive.
