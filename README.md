# Werkstudent Job Bot

A small Java bot that looks for new **Werkstudent (working student) IT jobs** around **Darmstadt and Frankfurt** and sends them to **Telegram**. It runs once a day on GitHub Actions, so no computer has to stay on.

## How it works

1. Fetches current postings from these sources:
   - [Bundesagentur für Arbeit Jobsuche](https://www.arbeitsagentur.de/jobsuche/) (public job search API)
   - [Arbeitnow](https://www.arbeitnow.com) (free public job board API)
2. Keeps only postings that
   - were first published in the last 15 days,
   - have "Werkstudent" / "Working Student" in the title,
   - match an IT topic in the title or in the occupation (e.g. software, data, cyber, informatik),
   - do not contain excluded words (e.g. senior, lead).
3. Remembers what it has already sent in `seen.txt` and only sends **new** postings.
4. Sends one Telegram message per new posting (title, company, location, link).

No external libraries are needed, only Java 11+ (the standard `HttpClient`).

## Setup

### 1. Create a Telegram bot

1. In Telegram, talk to [@BotFather](https://t.me/BotFather), send `/newbot` and follow the steps. You get a **bot token**.
2. Send any message to your new bot.
3. Open `https://api.telegram.org/bot<TOKEN>/getUpdates` in a browser and copy the number after `"chat":{"id":`. That is your **chat ID**.

### 2. Run it on GitHub Actions

1. Copy this repository to your own account (a fork works, but GitHub disables scheduled workflows in forks until you enable them in the **Actions** tab).
2. Go to **Settings → Secrets and variables → Actions** and add two repository secrets:
   - `TELEGRAM_TOKEN`
   - `TELEGRAM_CHAT_ID`
3. Open the **Actions** tab, choose **Job Bot** and click **Run workflow** once to test it.

The workflow in `.github/workflows/job-bot.yml` then runs every day around 08:00 UTC. GitHub may start scheduled runs a bit late. After each run the bot commits the updated `seen.txt` back to the repository.

### 3. Run it locally (optional)

Set the two environment variables and start the file directly:

```
set TELEGRAM_TOKEN=your-token
set TELEGRAM_CHAT_ID=your-chat-id
java src/JobBot.java
```

(On Linux or macOS use `export` instead of `set`.)

## Configuration

Everything is at the top of `src/JobBot.java`:

| Setting | What it does |
|---|---|
| `REQUIRED` | Words the title must contain (werkstudent, working student) |
| `TOPICS` | IT topics to match in title or occupation |
| `EXCLUDED` | Words that remove a posting (senior, lead, ...) |
| `MAX_AGE_DAYS` | Only postings published in the last N days |
| `cities` (in `main`) | Cities searched at the Bundesagentur |
| `ARBEITNOW_LOCATIONS` | Location words accepted from Arbeitnow |

## Notes

- Tokens are never stored in the code. They are read from environment variables or GitHub Secrets.
- The Bundesagentur API is a public endpoint without official documentation. It changed once already (v4 to v6), so it may need an update again some day.
- Arbeitnow provides its API for free and asks users not to abuse it and to link back to the site. This bot makes only a few requests per day, and every Arbeitnow posting links to [arbeitnow.com](https://www.arbeitnow.com).
- Built for personal use. Please respect the terms of the sources you use.
