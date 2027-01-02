# Wax Everywhere: listen when you are away from home

> **New, and tried in one way so far:** with Google and a Cloudflare Tunnel, from a computer and from a phone away from home. The other ways in step 4 are written
> from their makers' pages and not tried yet. If only you listen away from home, [Tailscale](#only-you-listen-tailscale) does it with nothing open.

You open `https://music.example.com` on any phone or computer, sign in with your Google account, and your music plays there. An evening, once.
In Wax Player this is called **Wax Everywhere**, and so is its page in the settings. In app-2026.26 and before, that page is called *Outside*.

`music.example.com` stands for a name of your own everywhere on this page. `192.168.1.20` stands for your NAS.

## Which way, and is it https?

| Where you listen | What to use | The address |
|---|---|---|
| At home | nothing more | `http`, at port 8780. It stays so, as many players cannot play from https |
| Away, only you | Tailscale, below | `http` too. Tailscale encrypts it already |
| Away, others too | Wax Everywhere, the rest of this page | always `https` |

## Only you listen: Tailscale

[Tailscale](https://tailscale.com) is a private network between your own devices. There is nothing to set in Wax Player and no port to open, and you have all of it, as at home:
the settings and your players too. The address in step 2 is tried over a real Tailscale network, the short name not yet.

1. Install Tailscale on the NAS and on your phone or computer, and sign in with the same account on both. For a Synology take the package from
   [Tailscale's page](https://tailscale.com/kb/1131/synology), not from the Package Center: Tailscale no longer supports that one.
   Tailscale signs a device out after about 180 days. Turn that off for the NAS: Tailscale's admin console > **Machines** > the NAS's menu > **Disable key expiry**.
   Only for the NAS, not for your phone. A device you lost or gave away: remove it there, under **Machines**.
2. Away from home, with Tailscale on, open `http://100.x.y.z:8780`, with the address that the Tailscale app shows beside the NAS.
   Or by the NAS's short name in that app, for example `http://nas:8780`. It needs Tailscale's *MagicDNS*, which is on unless somebody turned it off.
   The long name that ends in `.ts.net` may not open: browsers turn it into https.

Everybody in your Tailscale network, and everybody you share the NAS with there, has all of it without signing in, the settings too. For others, use Wax Everywhere.

- **It needs no https:** Tailscale encrypts everything on the way. Type `http://` and `:8780` in full, as a browser may make https of it. "Not secure" only means that the browser cannot
  see Tailscale's encryption.
- **Never use Tailscale Funnel for port 8780.** It is open to the whole internet, and that port has no sign-in.
- Music goes out as it is, which counts on mobile data. *Compressed music away from home* works through Wax Everywhere only.
- It does not open, and the NAS's firewall is on? Allow the addresses `100.64.0.0` with the mask `255.192.0.0`, for port 8780 only, not for all ports (Control Panel > Security >
  Firewall).

The rest of this page is for others too, or for any browser without Tailscale.

## How it works

Wax Player has two doors:

| | For whom | Sign-in |
|---|---|---|
| Port **8780** | home, as you use it today | none. It must never be reachable from the internet |
| Port **8782** | outside | with Google, and only people on your list, and guests of [a jam](jam.md) while one runs |

A **reverse proxy** stands between the internet and the second door: it has the certificate that makes `https` work, and passes on what comes for
your name. Your NAS has one built in.

**Outside there is:** your library, search, playlists, likes, tags, history and stats, and playing on the phone or computer you hold.
**Only at home there is:** the settings, your players, and changing covers or albums.

**Good to know before you decide.** An open address is tried by strangers every day, and it never becomes free of risk. Whoever gets into your Google
account gets in here too. If only you listen away from home, [Tailscale](#only-you-listen-tailscale) does it with nothing open.

## Before you begin

1. **Take the old way away.** Nothing may lead from the internet to port 8780. Look on the router for a rule for that port, for a "DMZ" or "exposed host"
   that points at the NAS, and for ports opened by themselves (UPnP). Then look at your proxy's rules and your tunnel. Remove what you find. That door has no
   sign-in: until the switch in step 5 is turned on, Wax Player lets in whoever comes this way, and even after that it cannot always tell.
2. **Set an admin PIN** in Settings > Profiles. Whoever has it decides who comes in, so without one the second door cannot be opened. If you
   ever forget it: delete `admin.json` in Wax Player's data folder. That closes the door within seconds. Set a new PIN, then turn the switch on again. The same closes it
   when that file is damaged and no PIN is taken any more.
3. **Turn on 2-Step Verification** for your Google account: [myaccount.google.com/security](https://myaccount.google.com/security).
4. **Have a name that leads to your home.** A domain of yours, or a free one from the NAS: **Control Panel > External Access > DDNS**. A number such
   as `203.0.113.7` does not work: Google wants a name and https. Best is a name that you use for nothing else: a browser that was at it once goes there
   by `https` only, for half a year, whatever the port. A page of the NAS that you open as `http://` with this same name, like `http://music.example.com:5000`,
   then no longer opens in it. By the NAS's IP address it does.
5. **Check that name.** It has to lead to your home's public number, the one that a "what is my IP" page shows, and to follow it when it changes (that is what DDNS
   does). If the router itself says that its internet address is another one, your provider shares one number among several homes: then no port can be
   opened, and only a tunnel works. Cloudflare's needs a domain that is at Cloudflare, and a tunnel you have made there.

The name is no secret. Certificates are listed in public, so strangers will find it. The list of people is what keeps them out, and for [a jam](jam.md) its code.

## 1. Give Wax Player the address

Nothing is open yet: the switch in **Settings > Wax Everywhere** stays off until steps 2 and 3 are done. That page is an admin's, and there at home only.

In **Settings > Wax Everywhere**, under *The address for outside*, type `https://music.example.com` and **Save**. Under *Google* appears a line like
`https://music.example.com/auth/callback`. You need it in the next step.

## 2. Make a sign-in at Google

Free, and made once. Google changes these pages now and then, so a word may differ.

1. Open [console.cloud.google.com](https://console.cloud.google.com) and make a new project. Any name.
2. Open **Google Auth Platform**, at [console.cloud.google.com/auth/clients](https://console.cloud.google.com/auth/clients) (Settings > Wax Everywhere leads there too). The first time it asks for an app name (any), your e-mail address, and the audience:
   - **External**: you, and later others from your list.
   - **Personal**, if Google offers it: only the account that makes this can ever sign in. That is one more lock if nobody else will listen, but it
     cannot be changed later: for others you would make a new project.
3. **Clients > Create client**, type **Web application**. As the **authorized redirect URI**, paste the line from Settings > Wax Everywhere, exactly as it is.
4. **Create**. Google shows a **client ID** and a **client secret**. The secret is shown **this once only**: leave the page open until it is saved.
5. In **Settings > Wax Everywhere**, paste both and **Save**. Or press **Download JSON** at Google, before you close that page, and choose the file there: it fills in both, and tells you if Google
   does not have the line of step 3. The secret is in the file, so delete it from your downloads afterwards.

You need no scopes, no logo and no verification. Wax Player asks Google for the e-mail address and nothing else. An app that asks for no more
than that also lets in accounts that are not among Google's "test users": **the list in Wax Player is what counts, not the one at Google.**

## 3. Say who may come in

In **Settings > Wax Everywhere**, **Add yourself**: the e-mail address of your Google account, and your profile. Each address is one profile.

Leave the switch off for now.

## 4. Send the name to port 8782

One of these. In all of them the target is port **8782**, never 8780.

<details open>
<summary><b>Synology</b></summary>

**On the router**, send ports **443** and **80** to the NAS, and no other: not 8780, and not 8782 either. Port 80 is for the certificate, now and at each renewal.

**What else that opens.** From then on the internet reaches whatever your NAS answers on 443 and 80: your other reverse proxy rules, Web Station, and DSM's own apps by their
short addresses, such as `/file`. Look through Control Panel > Login Portal, **Applications** and **Advanced**, and give DSM's accounts strong passwords and 2-factor sign-in.

**The certificate:** Control Panel > Security > **Certificate**, **Add**, *Add a new certificate*, *Get a certificate from Let's Encrypt*. Domain name:
`music.example.com`, and your e-mail address.

**The rule:** Control Panel > Login Portal > **Advanced** > **Reverse Proxy** > **Create**. Any name, then:

| | Source | Destination |
|---|---|---|
| Protocol | HTTPS | HTTP |
| Hostname | `music.example.com` | `localhost` |
| Port | 443 | **8782** |

Under **Advanced Settings** there, tick *Use the error page sent back by target server*.

**Bring them together:** back in Security > Certificate, **Settings**, tab **Configure**, and choose the new certificate for `music.example.com`.

</details>

<details>
<summary><b>Caddy</b></summary>

It gets its certificate by itself. Ports 443 and 80 of the router lead to the machine Caddy runs on.

```
music.example.com {
    reverse_proxy 192.168.1.20:8782
}
```

</details>

<details>
<summary><b>nginx</b></summary>

With a certificate you already have. The lines about buffering let music begin at once, and let it stop at once for somebody you remove.

```nginx
server {
    listen 443 ssl;
    server_name music.example.com;
    ssl_certificate     /path/to/fullchain.pem;
    ssl_certificate_key /path/to/privkey.pem;

    location / {
        proxy_pass http://192.168.1.20:8782;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_buffering off;
    }
}
```

</details>

<details>
<summary><b>Cloudflare Tunnel</b></summary>

No port on the router has to be opened. **First turn on the switch of step 5, then add the route or start the tunnel:** from then on port 8780 refuses who comes from outside,
should the tunnel lead there by a slip. The switch will say that the address could not be checked: press **Check the address** once the tunnel runs.

In Cloudflare: **Networking > Tunnels**, your tunnel, **Routes > Add route > Published application**. Hostname `music.example.com`, Service URL
`http://192.168.1.20:8782`. Whoever gets into your Cloudflare account can lead such a tunnel anywhere in your home: turn on two-factor authentication there.

**With the tunnel on another machine**, such as a small computer that is always on, the internet has no direct way to the NAS: no port of the router is open, and
the tunnel leads to one port of the NAS only. What strangers send to the sign-in page is still answered by Wax Player on the NAS, so keep it up to date. That machine
has to be on and awake when you listen. Let only that machine reach port `8782` of the NAS (the firewall, below).

**A tunnel led by a file.** It needs no route in Cloudflare's pages. If a tunnel runs on that machine already for something else, make another one and leave that one as it is:

```
cloudflared tunnel login
cloudflared tunnel create wax-player
```

`login` is not needed where it was done before. It writes a file `cert.pem`, which can change all the tunnels of your account: show it to nobody, and keep it somewhere else
once the tunnel is made, as running it does not need that file. `create` says where it wrote the tunnel's own credentials, and its number. Whoever has those can run your
tunnel. Then a file `wax-player.yml`:

```yaml
tunnel: the-number-of-the-tunnel
credentials-file: /path/to/the-number-of-the-tunnel.json
ingress:
  - hostname: music.example.com
    service: http://192.168.1.20:8782
  - service: http_status:404
```

If Wax Player runs on the same machine as the tunnel, write `http://127.0.0.1:8782`. The last line refuses every other name. Then give the tunnel its name, and start it:

```
cloudflared tunnel --config wax-player.yml route dns the-number-of-the-tunnel music.example.com
cloudflared tunnel --config wax-player.yml run
```

It runs until the window is closed or the machine starts again. To keep it running, have the system start that last line (launchd on a Mac, systemd on Linux). Not with
`cloudflared service install` where another tunnel runs: it may take that one's place.

With the switch off, the address shows an error page (502): that is right.

Cloudflare can read what passes through. Its terms also say that it may limit an account that sends a lot of audio or other large files
[without a paid service for that](https://www.cloudflare.com/service-specific-terms-application-services/).

</details>

If the NAS's own firewall is on (Control Panel > Security > Firewall): with the proxy on the NAS, allow TCP `443` and `80` from everywhere, and leave `8780` for your home
network only. With the proxy or the tunnel on another machine, allow `8782` from that machine only.

The NAS itself asks Google when somebody signs in, so it has to reach the internet. Nothing has to reach it for that.

## 5. Open it, and check with a phone

**At home, go on as today**, with `http://192.168.1.20:8780`. The address for outside may not open on your own Wi-Fi: many routers do not lead back in, and that is no mistake
here. If you use a name of your own at home, write it down first, or it stops working when the switch goes on (and from a page opened by that name, the switch refuses): a line `- ALLOWED_HOSTS=home.example.com` in the project's
file. It has to be another name than the one for outside.

In **Settings > Wax Everywhere**, turn on **Open to the outside**. Wax Player then asks its own address, and says under the switch where it leads:

| It says | What to do |
|---|---|
| *leads to port 8782, as it should* | Go on with the phone |
| *leads to port 8780*, with or without *https*, or *Port 8780 answers* | **Turn to the router and the proxy now**, before anything else: step 4, and *Before you begin*. Then **Check the address** |
| *Could not be checked*, or *Not all of it could be checked* | Mostly no fault, but no all-clear either: many homes cannot see themselves from outside. The phone tells |
| *something answers at its port 8780 too* | On the phone, in a browser that has never been at your address, `http://music.example.com:8780` must not open. If it does, take that way away |
| *does not find the name* | Made a short while ago? Your home may take up to an hour to know it, while it works elsewhere: check again later. Else look at the spelling, then at *Before you begin*: does the name lead to your home yet? |
| *something else answers*, with 502, 503 or 504 | The proxy does not reach port 8782: look at its rule, and at the firewall. With another number it may be the router's own page |
| *Browsers will not trust its certificate* | The proxy shows another one: step 4 |

It sees the way from inside your home only, so the phone comes in every case. Take one and **turn its Wi-Fi off**, so that it really comes from outside.

| Try this | It has to say |
|---|---|
| **First of all,** open `http://203.0.113.7:8780`, with your home's public number in its place (at home, a "what is my IP" page shows it), then `http://music.example.com:8780` | the browser cannot connect, both times. **If Wax Player answers, even with a refusal,** something still leads to port 8780: take that away now |
| Open `https://music.example.com` | *Sign in to listen* |
| Sign in with a Google account that is **not** on your list | *This account is not on the list*. With the audience **Personal**, Google refuses it itself: that is right too |
| Sign in with yours | your library. Play something |
| Open **Stats**, and look for **Settings** | your own stats; there are no settings |
| At home, in Settings > Wax Everywhere, press **Remove** beside this phone | within a few seconds the phone is back at *Sign in to listen* |
| Open every other name or address that ever led to Wax Player | the same: nothing answers |

Do this again whenever you change something on the router or the proxy, and press **Check the address** in Settings > Wax Everywhere too. A browser that was
at your address once goes there by `https` only, for half a year, at every port. So `http://music.example.com:8780` tells you nothing in it any more: use
a browser that has never been there. The address with the number goes on telling the truth in any, but only for a number like `203.0.113.7`: if your
name leads to an IPv6 address too, one with colons, the name has to be looked at as well.

## From day to day

- **Somebody else:** give them a profile (Settings > Profiles), then **Add a person** in Settings > Wax Everywhere. Tags belong to everybody: whoever comes in can add
  and remove them. Two people with the same profile share its likes, history and playlists.
- **A lost phone:** Settings > Wax Everywhere, **Remove** beside it, under *Signed in now*. Until then whoever holds it can also change or delete your playlists, for good
  too. A backup from before has them. Remove is for the outside only: at home nobody needs to sign in, so if the phone knows your Wi-Fi password, change that too. Then
  look at your Google account.
- **Taking somebody off the list** signs them out of every browser at once. What else is listed under *Signed in now* has its own **Remove**.
- **Not used for 30 days:** above the list the page then offers to remove those, and shows which ones first. Use at home is not counted. An invited device needs a new invitation after that.
- **Remove all**, under *Signed in now*, signs out everybody at once. Whoever is on your list can sign in again.
- **Friends for an evening** need no place on the list: [a jam](jam.md) lets them search your music and add songs to what plays at home. They cannot listen.
- A browser stays signed in until nobody has used it for 90 days.
- **Little mobile data, or a slow line:** turn on **Compressed music away from home**, under *Mobile data*. Lossless music then comes as MP3 at 256 kbit/s, for everybody who listens
  away from home. The NAS makes it while it plays. At home nothing changes.
- **Keep Wax Player and the NAS up to date**: Settings > Updates can install new versions at night.

## Close it

**For now:** turn off **Open to the outside**. From then on nobody gets anything more, and whoever opens the address sees an error page of the proxy. A track that a phone has
loaded already may play on to its end.

**For good**, in this order:

1. Turn the switch off.
2. Take away the proxy's rule, or the tunnel's route, and close the ports on the router that nothing else needs.
   A tunnel led by a file: stop it, and what starts it. Delete the name's DNS record in Cloudflare, then the tunnel (`cloudflared tunnel delete`, with its number), then the file with its credentials.
3. At Google, delete the client.
4. If nobody may ever open it again, not even an admin: a line `- OUTSIDE=0` in the project's file.

Once the switch has been used, port 8780 refuses whoever shows that they come from outside, also when the switch is off again. To have it as before, delete `google-signin.json` in
Wax Player's data folder and start Wax Player again. **Do that only when nothing leads from the internet to your home any more:** if a tunnel or a proxy still leads to port 8780,
everybody who knows the address is in then, without a sign-in. After going back to version 26.22 or older, port 8780 may
answer outside like that again too.

## Never show these to anybody

Not in a chat, a forum, an issue or a picture:

- the **client secret**. If it got out: in Google's **Clients**, open yours, **Add secret**, paste the new one in Settings > Wax Everywhere, then disable and delete the old one there;
- the files `google-signin.json`, `signed-in.json`, `devices.json` and `admin.json` in Wax Player's data folder. No backup has them, so after moving to another machine you set this
  page up again. If you copy the whole data folder instead, both machines know the same browsers: use **Remove all** on the one you give away;
- an address that contains `/auth/callback?`, if the browser ever stops there while signing in: it holds a code.

## If something goes wrong

| What you see | What to do |
|---|---|
| Google says `redirect_uri_mismatch` | The line at Google is not exactly the one in Settings > Wax Everywhere. A change there can take from five minutes to a few hours |
| Google says `client_user_mismatch` | The audience is **Personal**, and this is another account than the one that made the project |
| Google says `deleted_client` or `invalid_client` | The client is gone, or the ID is wrong. Google deletes one that nobody used for six months. Paste the ID again under *Address and Google*, or make a new client |
| *The sign-in does not work now* | Mostly the client secret is wrong: paste it again. A full disk can cause it too |
| *Google does not answer* | The NAS does not reach Google. Whoever is signed in goes on listening |
| *Closed at the moment* | Wax Player cannot use its settings for outside. Look at Settings > Wax Everywhere, then turn the switch off and on |
| *Google has not confirmed this address* | Confirm it in that Google account |
| *This account is not on the list* | Compare the address it shows with the one in the list; capitals do not matter. If they are the same: is the person's profile still there? If so, **Remove** them and add them again |
| *Too many tries* | Wait a few minutes. Strangers can cause it too; who is signed in goes on listening |
| Settings > Wax Everywhere says *Could not be opened* | Something else uses port 8782. Add `- OUTSIDE_PORT=8783` to the file, and send the proxy there |
| The browser warns about the certificate | The proxy uses another one: on a Synology, *Bring them together* in step 4 |
| Settings > Wax Everywhere says *It closed by itself* | The file with the admin PIN was gone. Set a PIN, look at who may come in, then turn the switch on again |
| Settings > Wax Everywhere says *An update left it closed* | It is opened by the switch alone now, and only with an admin PIN. Look at who may come in, then turn it on again |
| An error page of the proxy, 502 or 504 | It does not reach Wax Player. Is the switch on? Is the port 8782, the address right, the firewall open? |
| At home: *from outside, open Wax Player by the address made for that*, or the browser cannot connect | You opened port 8780 by the name for outside, or through a proxy. At home, use the NAS's IP address |
| At home: *Wax Player does not know this address* | A name of your own that you use at home has to be written down once this is on: `- ALLOWED_HOSTS=home.example.com` |
