package com.jobhunter.source.email;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jobhunter.model.ApplicationEvent.Kind;
import com.jobhunter.util.Text;

/**
 * Recognises application-status e-mails without AI: confirmations, "application viewed", assessments, interviews,
 * rejections and offers.
 * <p>
 * Precision comes first: a wrong rejection or offer, or a status made from a job alert, newsletter or marketing mail,
 * corrupts the tracker, so anything unclear returns null. How it decides:
 * <ul>
 * <li>The real sender address (never the display name) decides which kinds a mail may carry: job boards only through
 * their own templates, test platforms only assessments (and live coding interviews), schedulers only interviews,
 * e-signature services only offers, free-mail senders never an offer.</li>
 * <li>Alerts, newsletters, promotions, OTP / account mails, draft nudges, surveys, withdrawals, money requests, recruiter
 * cold outreach and non-job "applications" (cards, loans, admissions, visas) are dropped before anything else.</li>
 * <li>An employer's or free-mail sender's mail needs job words (footer words such as "Careers" do not count) or a recruiting
 * sender ("Acme Careers", hr@): Swiggy's "the offer on your order was cancelled" must never reach a Swiggy application.
 * Free mail must also name the reader's own application. Course, coaching and content marketing, contests, the reader's
 * employer's HR mail and interviews that are not the reader's (exit, user research, visa, invitations to interview someone)
 * give nothing.</li>
 * <li>A reply is read only above the quoted earlier mail; a portal's round-up of several applications gives nothing.</li>
 * <li>Only strong phrases count. "Unfortunately" or "congratulations" alone never decide; conditional sentences
 * ("should we decide to move forward with other candidates") and disclaimers ("we never ask for money for a job
 * offer") are ignored.</li>
 * <li>Strongest signal wins: offer &gt; rejected &gt; interview &gt; assessment &gt; applied &gt; viewed; an offer
 * and a rejection in one mail is unclear and gives no status.</li>
 * </ul>
 * Withdrawals have no status of their own and are ignored.
 */
public final class StatusClassifier {

    /**
     * @param templated true when a job board's own status template was recognised (LinkedIn "Your application was sent
     *                  to ...", Indeed "Indeed Application: ...", Naukri "You applied for ..."): such mails are status
     *                  mails even though their body is laid out like a job digest
     */
    public record Result(Kind kind, String company, String title, String evidence, boolean templated) {
        public Result(Kind kind, String company, String title, String evidence) {
            this(kind, company, title, evidence, false);
        }
    }

    /** Who sent the e-mail, judged by the real sender address only. */
    public enum Sender { IGNORED, JOB_BOARD, ATS, TEST_PLATFORM, SCHEDULER, ESIGN, FREE_MAIL, COMPANY }

    private record Found(Kind kind, String evidence, boolean templated, String company, String title) {
        Found(Kind kind, Matcher m) {
            this(kind, m.group(), false, null, null);
        }
    }

    private StatusClassifier() {}

    private static Pattern p(String re) {
        return Pattern.compile(re, Pattern.CASE_INSENSITIVE);   // ASCII case folding is enough for these English phrases
    }

    // ------------------------------------------------------------------ senders

    private static final List<String> IGNORED_DOMAINS = List.of("jobalert.indeed.com", "match.indeed.com", "jobsalert.shine.com",
            "jobs2web.com", "mail.jobs.hr.cloud.sap.com", "mail.jobs.hr.sapcloud.cn", "instahyremarketing.com");
    /** Address parts used only for alerts, digests and marketing, at any domain. */
    private static final Pattern IGNORED_LOCAL = p("(?:^|[._+-])(?:job-?alerts?|naukrialerts|alerts?|newsletters?|digest|marketing|"
            + "promo(?:tions?)?|deals|news)(?:$|[._+-])");
    /** LinkedIn senders that never carry an application status (alerts, digests, InMail, network news). */
    private static final Pattern LINKEDIN_IGNORED = p("^(?:jobalerts-noreply|jobs-listings|messaging-digest-noreply|messages-noreply|"
            + "inmail-hit-reply|hit-reply|invitations|notifications-noreply|news|editors-noreply|groups-noreply|learning|linkedin|"
            + "member|security-noreply)$");

    private static final List<String> JOB_BOARDS = List.of("linkedin.com", "naukri.com", "naukrigulf.com", "indeed.com",
            "indeedmail.com", "indeedemail.com", "instahyre.com", "foundit.in", "monsterindia.com", "monster.com", "glassdoor.com",
            "glassdoor.co.in", "glassdoor.co.uk", "wellfound.com", "angel.co", "cutshort.io", "hirist.tech", "hirist.com",
            "iimjobs.com", "shine.com", "timesjobs.com", "apna.co", "internshala.com", "unstop.com", "freshersworld.com",
            "workindia.in", "jobhai.com", "simplyhired.com", "ziprecruiter.com", "dice.com", "uplers.com", "turing.com", "hasjob.co",
            "hirect.in", "talent500.co", "expertia.ai", "jobsforher.com", "herkey.com", "placementindia.com", "jooble.org",
            "adzuna.in", "careerjet.co.in", "firstnaukri.com", "workatastartup.com", "joinsuperset.com", "weekday.works");
    private static final List<String> ATS = List.of("greenhouse.io", "greenhouse-mail.io", "lever.co", "hire.lever.com",
            "myworkday.com", "myworkdayjobs.com", "ashbyhq.com", "smartrecruiters.com", "icims.com", "taleo.net",
            "successfactors.com", "successfactors.eu", "sapsf.com", "sapsf.eu", "oraclecloud.com", "workablemail.com",
            "workable.com", "keka.com", "zohorecruit.com", "zohorecruit.in", "zohorecruit.eu", "darwinbox.in", "darwinbox.com",
            "darwinbox.io", "eightfold.ai", "freshteam.com", "recruitee.com", "breezy.hr", "breezyhr.com", "jobvite.com",
            "bamboohr.com", "personio.de", "personio.com", "teamtailor.com", "teamtailor-mail.com", "pinpointhq.com",
            "pinpoint.email", "tal.net", "brassring.com", "njoyn.com", "beapplied.com", "turbohire.co", "recruitcrm.io",
            "hirequotient.com", "skillate.com", "manatal.com", "applytojob.com", "jazzhr.com", "avature.net", "phenompeople.com",
            "comeet.co", "comeet.com", "ripplehire.com", "zwayam.com", "recruiterbox.com");
    private static final List<String> TEST_PLATFORMS = List.of("hackerrank.com", "hackerrankforwork.com", "hackerearth.com",
            "codility.com", "mettl.com", "codesignal.com", "imocha.io", "testgorilla.com", "hirepro.in", "shl.com",
            "aspiringminds.com", "myamcat.com", "talview.com", "glider.ai", "cocubes.com", "xobin.com", "hirevue.com", "karat.io",
            "karat.com", "coderpad.io", "devskiller.com", "qualified.io", "harver.com");
    private static final List<String> SCHEDULERS = List.of("calendly.com", "goodtime.io", "cal.com", "youcanbook.me", "doodle.com",
            "zcal.co", "savvycal.com", "zoom.us");
    private static final List<String> ESIGN = List.of("docusign.net", "docusign.com", "echosign.com", "adobesign.com",
            "signeasy.com", "leegality.com", "digio.in", "zohosign.com", "hellosign.com", "dropboxsign.com", "pandadoc.com",
            "signnow.com");
    /** Free-mail and person-to-person relay domains (by registrable label): the domain never names the employer. */
    private static final Set<String> FREE_MAIL = Set.of("gmail", "googlemail", "yahoo", "ymail", "rocketmail", "outlook", "hotmail",
            "live", "msn", "icloud", "me", "mac", "aol", "rediffmail", "rediff", "proton", "protonmail", "pm", "zoho", "zohomail",
            "gmx", "mail", "yandex", "tutanota", "tuta", "fastmail", "hey", "inbox", "wellfound");
    private static final Set<String> SECOND_LEVEL = Set.of("co", "com", "org", "net", "ac", "gov", "edu", "nic", "res", "gen",
            "firm", "ind");

    public static Sender senderOf(String senderDomain, String local) {
        String d = lower(senderDomain).trim();
        String l = lower(local).trim();
        if (d.isEmpty()) return Sender.FREE_MAIL;
        if (inDomains(d, IGNORED_DOMAINS) || IGNORED_LOCAL.matcher(l).find()) return Sender.IGNORED;
        if (inDomains(d, List.of("linkedin.com")) && LINKEDIN_IGNORED.matcher(l).matches()) return Sender.IGNORED;
        if (inDomains(d, List.of("google.com"))) {
            if (l.startsWith("notify-noreply")) return Sender.IGNORED;          // Job Alerts from Google
            if (l.startsWith("calendar-notification")) return Sender.SCHEDULER;
            return Sender.COMPANY;                                              // Google as an employer
        }
        if (inDomains(d, ESIGN)) return Sender.ESIGN;
        if (inDomains(d, SCHEDULERS)) return Sender.SCHEDULER;
        if (inDomains(d, TEST_PLATFORMS) || (inDomains(d, List.of("mercer.com")) && l.contains("mettl"))) return Sender.TEST_PLATFORM;
        if (inDomains(d, ATS)) return Sender.ATS;
        if (inDomains(d, JOB_BOARDS)) return Sender.JOB_BOARD;
        if (FREE_MAIL.contains(registrableLabel(d))) return Sender.FREE_MAIL;
        return Sender.COMPANY;
    }

    /** True when the sender's real domain belongs to an applicant system, test platform, scheduler or job portal. */
    static boolean atsDomain(String senderDomain) {
        Sender s = senderOf(senderDomain, "");
        return s == Sender.ATS || s == Sender.TEST_PLATFORM || s == Sender.SCHEDULER || s == Sender.JOB_BOARD;
    }

    /** True for job portals (LinkedIn, Naukri, Indeed, ...), whose status mails share the layout of their job digests. */
    public static boolean jobBoard(String senderDomain) {
        return inDomains(lower(senderDomain).trim(), JOB_BOARDS);
    }

    // ------------------------------------------------------------------ mails that are never status mails

    /** Job alerts and recommendations (alerts.json), from any sender. */
    private static final Pattern ALERT_SUBJECT = p("(?:job alert|jobs? for you|\\bnew jobs?\\b|jobs? matching|matching jobs|"
            + "recommended jobs?|job recommendations?|jobs? you may|you may be a (?:good )?fit|may be a good fit|is hiring|are hiring|"
            + "we'?re hiring|now hiring|new openings?|top openings|top jobs|matching your (?:profile|preferences|search|skills)|"
            + "(?<!applied for )\\b\\d+\\+? (?:new )?(?:jobs|openings|roles|positions|vacancies)\\b|\\bjobs? (?:near|in) |"
            + "latest job matches|has been created|new job in your inbox|matched new opportunit|similar jobs|jobs based on|"
            + "\\bapply now|\\bapply today|easy apply|job of the day|jobs digest|weekly jobs)");
    /** Newsletters, promotions, events and career-advice content. */
    private static final Pattern MARKETING_SUBJECT = p("(?:\\bnewsletter|\\bwebinar|\\d+\\s?% off|\\bsale\\b|\\bdiscount|\\bcoupon|"
            + "\\bcashback|\\bspecial offer|\\bexclusive offer|\\blimited[- ]time|\\boffer ends|\\bbest offers?\\b|\\bfestive|"
            + "\\bblack friday|\\bcyber monday|\\bfree trial|\\bupgrade\\b|\\bpremium\\b|\\bsubscribe|\\bmasterclass|\\bworkshop|"
            + "\\bbootcamp|\\bcourse\\b|\\bcertification|\\bcertificate|\\bebook|\\bpodcast|\\btips\\b|\\bguide\\b|\\bhow to\\b|"
            + "\\bcareer (?:fair|expo|advice)|\\bhiring event|\\bjob fair|\\bwalk[- ]?in|\\bmega (?:drive|job)|\\bhiring drive|"
            + "\\bregistration (?:status|confirmed|successful|open)|\\bregister now|\\bresume (?:builder|review|score|writing)|"
            + "\\bprofile (?:views?|strength|score|visibility)|\\bviewed your profile|\\bappeared in \\d+ searches|"
            + "\\binterview (?:tips|questions|prep|preparation|guide|skills|kit|course|coaching|practice)|\\bmock (?:interview|test)|"
            + "\\bpractice (?:interview|test)|\\btest series)");
    /** OTP, verification and candidate-account mails (30% of post-apply mail in the Resumly study). */
    private static final Pattern ACCOUNT_SUBJECT = p("(?:\\botp\\b|one[- ]time (?:password|passcode|pin|code)|verification code|"
            + "\\bverify your (?:e-?mail|account|candidate account|identity|profile)|confirm your (?:e-?mail|account|registration|"
            + "subscription)|activate your (?:account|profile)|\\baccount (?:created|activation|verification|activated)|"
            + "(?:create|set up) your (?:candidate )?account|\\bpassword\\b|sign[- ]?in (?:link|code)|log[- ]?in (?:code|link|otp|attempt|"
            + "alert)|security (?:code|alert)|\\b\\d{4,8} is your|welcome to (?:the |our )?(?:\\w+ )?(?:talent community|community|"
            + "portal)|talent (?:community|network|pool)|job alert subscription|\\bsubscription\\b)");
    private static final Pattern ACCOUNT_BODY = p("(?:your (?:one[- ]time|verification|otp|security|login|sign[- ]in) (?:code|password|"
            + "passcode|pin) is|\\b\\d{4,8}\\b is your (?:otp|code|verification)|use (?:this|the following) (?:code|otp)\\b|"
            + "enter (?:this|the following) (?:code|otp)\\b)");
    /** "Finish your application" nudges and weekly summaries. */
    private static final Pattern DRAFT_SUBJECT = p("(?:\\b(?:finish|complete|continue|resume) your (?:job )?application|"
            + "\\bapplication (?:is )?(?:incomplete|in progress|saved as draft|draft)|incomplete application|you started an application|"
            + "do you want to finish|application updates this week|\\bsaved jobs?\\b|jobs? you saved|still interested in\\b)");
    /** Candidate surveys ("we'd love your feedback"). */
    private static final Pattern SURVEY = p("(?:\\bsurvey\\b|questionnaire|feedback (?:request|form)|(?:love|like|value|appreciate) "
            + "(?:your|to (?:hear|get) your) (?:feedback|thoughts|input)|share your (?:feedback|experience|thoughts)|rate (?:your|us|the)\\b|"
            + "how (?:did we do|was your (?:experience|interview experience|application experience))|candidate experience|"
            + "net promoter)");
    /** Replies to a calendar invitation sent by someone else. */
    private static final Pattern RSVP_SUBJECT = p("^(?:accepted|declined|tentative(?:ly accepted)?)\\s*:");
    /** Withdrawal confirmations: no status of their own, and never an "applied". */
    private static final Pattern WITHDRAWN = p("(?:\\b(?:you(?:'ve| have)?|we(?:'ve| have)?) (?:successfully )?withdrawn (?:your|the) "
            + "application|\\b(?:your |the )?application (?:has been|was|is) (?:successfully )?withdrawn|\\bapplication withdrawn|"
            + "\\bwithdrawal (?:request|confirmation|confirmed)|\\brequest to withdraw (?:your|the) application)");
    /** Job scams ask for money (Naukri: "a dead giveaway of any fraudulent job offer is asking for money"). */
    private static final Pattern FEE_REQUEST = p("(?:\\b(?:registration|security|refundable|training|processing|verification|"
            + "joining|laptop|kit|uniform|onboarding|interview|documentation|document|certificate|medical|bgv|background "
            + "verification|caution|courier|admin|administrative|id card) (?:fee|fees|charges?|deposit|amount)\\b|\\b(?:pay|deposit|"
            + "transfer|remit)\\s+(?:a |the |an |only )?(?:registration |security |refundable |small |nominal |one[- ]time )?(?:fee\\b|"
            + "amount of|sum of|rs\\.?\\s?\\d|inr\\s?\\d|\\u20B9\\s?\\d|\\$\\s?\\d)"
            + "|\\b(?:kindly|please|need to|have to|must|required to) (?:pay|deposit|transfer|remit)\\b[^.\\n]{0,50}?(?:rs\\.?|inr|"
            + "\\u20B9)\\s?\\d"
            + "|\\b(?:via|through|using) (?:upi|gpay|google pay|phonepe|paytm|bhim)\\b|\\bupi (?:id|handle|transfer|payment)\\b)");
    /**
     * A fee with an amount, checked before fraud-warning sentences are dropped: "there is no interview required, only a
     * refundable deposit of Rs 2,500" reads like a disclaimer but asks for money.
     */
    private static final Pattern FEE_AMOUNT = p("(?:\\b(?:fees?|charges?|deposit)\\b[^.\\n]{0,40}?(?:rs\\.?|inr|\\u20B9)\\s?\\d|"
            + "(?:rs\\.?|inr|\\u20B9)\\s?\\d[\\d,]*(?:\\.\\d+)?(?:/-)?[^.\\n]{0,30}?\\b(?:fees?|charges?|deposit)\\b)");
    /** Fraud warnings and "we never ask for money" footers: dropped before matching, so their "offer" words do not count. */
    private static final Pattern DISCLAIMER = p("(?:\\b(?:never|not|doesn't|does not|don't|do not|will not|won't|no)\\b[^.\\n]{0,60}"
            + "\\b(?:ask\\w*|charg\\w*|request\\w*|demand\\w*|collect\\w*|seek\\w*|requir\\w*)\\b[^.\\n]{0,60}\\b(?:money|fees?|payment|"
            + "deposit|charges)\\b|\\bbeware\\b|\\bphishing\\b|\\bimpersonat\\w*|\\bspoof\\w*|\\bfraudsters?\\b|\\b(?:fake|fraudulent|bogus|"
            + "scam)\\b[^.\\n]{0,20}\\b(?:offers?|jobs?|recruit\\w*|e-?mails?|calls?|messages?|websites?|agents?|letters?|interviews?)\\b|"
            + "\\b(?:job|recruitment|hiring|employment) (?:fraud|scams?)\\b)");
    /** Interview-prep and practice content inside otherwise normal mails. */
    private static final Pattern STRIP_MARKETING = p("\\b(?:interview (?:tips|questions|prep(?:aration)?|guide|skills|kit|course|"
            + "coaching|practice|hacks|masterclass|bootcamp|webinar|workshop|series|training|mastery|roadmap|playbook|strategy "
            + "session)|mock (?:interviews?|tests?|coding)|practice (?:interviews?|tests?|questions|problems)|"
            + "test series|ai (?:mock )?interview practice|(?:ace|crack|nail|prepare for|prep for|get ready for) (?:your|the|any|an?) "
            + "(?:next |upcoming |dream |tech |coding |first )?(?:interview|test|assessment)s?|interview-ready|"
            + "(?:before|ahead of) (?:your|the|any) next (?:big |coding |technical |tech )?interview|"
            + "top \\d+ (?:interview )?questions)\\b");
    /**
     * Course, coaching, community and content marketing ("our hiring partners released offer letters to 350+ learners",
     * "read our new blog"): never a status, even with hiring words in it.
     */
    private static final Pattern MARKETING_BODY = p("\\b(?:enrol(?:l)?(?:ment)? (?:now|today|is open|open)|hiring partners|placement "
            + "(?:assistance|guarantee|support|record|report|stats)|learners|masterclass|seats? (?:left|"
            + "remaining|filling fast)|batch starts|course fee|no[- ]cost emi|free (?:demo|trial|class|webinar|session|masterclass|"
            + "counsel\\w*)|webinar|live session|fireside chat|newsletter|read (?:our|the) (?:new |latest |full )?(?:blog|article|"
            + "story)|blog post|podcast|episode|watch (?:the|our) (?:full |new )?(?:video|interview|episode))\\b");
    /**
     * Interviews that are not the reader's own job interviews: exit, user-research, press, visa or admission interviews,
     * and mails to the reader as an interviewer (Greenhouse interview kits, scorecards, panel invitations).
     */
    private static final Pattern NOT_MY_INTERVIEW = p("\\b(?:(?:exit|stay|user|customer|research|usability|podcast|press|media|"
            + "informational|news|radio|tv|alumni|visa|embassy|consular|admissions?)\\s+"
            + "interviews?\\b|you(?:'re| are| will be)? (?:interviewing|going to interview) (?:the |this |a |our )?(?:candidates?|"
            + "applicants?)\\b|interview(?:ing)? the (?:candidate|applicant)\\b|scorecards?\\b|"
            + "interview kits?\\b|(?:as|be|become) (?:an |a |the )?(?:interviewers?|panel(?:ist|lists?))\\b|(?:added|assigned) (?:to|as) "
            + "(?:the |an? )?(?:interview(?:ers?| panel)|panel(?:ists?)?)\\b|submit (?:your |the )?(?:interview )?feedback\\b"
            // "you're scheduled to interview Rahul Kumar" (the reader interviews); "... to interview with Acme" is a candidate's
            + "|you(?:'re| are| have been) (?:scheduled|booked|requested|assigned) to interview\\b(?! (?:with|for|at|on|in|via|over|"
            + "by)\\b))");
    /** "Applications" that are not jobs: cards, loans, admissions, visas, papers, accelerators, contests. */
    private static final Pattern NON_JOB = p("\\b(?:(?:credit|debit|platinum|gold|travel|forex|prepaid|rewards?|co-?branded|fuel) "
            + "cards?|card (?:application|approval|limit|account|variant|delivery)|cardmember|loans?|emi|credit (?:limit|score|line|"
            + "report)|cibil|pre-?approved|postpaid|pay later|insurance (?:application|policy|claim|proposal|plan|premium)|"
            + "(?:term|health|life|motor|car|bike|travel|home) (?:insurance|plan)|policy (?:application|proposal|number|document|"
            + "holder)|premium (?:payment|due|receipt)|kyc|account opening|bank account|(?:savings|current|salary|demat|trading|nri) "
            + "account|demat|mutual fund|membership|admissions?|university application|college application|"
            + "enrol(?:l)?ment|scholarship|fellowship application|(?:m\\.?tech|b\\.?tech|m\\.?sc|mba|pgdm|pgp|ph\\.?d|doctoral|"
            + "master'?s|bachelor'?s|degree|diploma) (?:program(?:me)?s?|course|admission|application)|entrance (?:exam|test)|"
            + "admit card|hall ticket|exam(?:ination)? (?:result|schedule|centre|center|fee|form|registration)|semester|"
            + "visa (?:application|appointment|status|interview|slot|stamping|fee)|consulate|embassy|biometrics? appointment|"
            + "passport (?:application|seva)|pan card|aadhaar|tender|rental application|tenancy|apartments?|lease agreement|"
            + "grant application|accelerator|incubator|manuscript|paper (?:submission|id|title)|abstract submission|"
            + "call for (?:papers|proposals|speakers)|speaker application|talk proposal|hackathon|contest|competition (?:entry|round|"
            + "results?|registration|winners?)|lucky draw|giveaway|sweepstakes?|raffle|lottery|quiz|olympiad|grand finale|"
            + "leave (?:request|application|balance)|attendance (?:regulari[sz]ation|request)|regulari[sz]ation|expense claim|"
            + "reimbursement (?:claim|request)|payslip|salary slip|timesheet|appraisal|promotion|salary revision|revised (?:ctc|"
            + "salary|compensation)|increment letter|relieving letter|experience letter|full and final)\\b");
    private static final Pattern JOB_STRONG = p("\\b(?:job|jobs|position|role|career|careers|interview\\w*|vacancy|hiring|recruit\\w*|"
            + "candidature|candidacy|employment|requisition|offer letter)\\b");
    /**
     * Words that only mails about a job use (guards against newsletters and consumer mail). Footer words ("Careers",
     * "Jobs", "We're hiring") and "application" (cards, loans, memberships) do not count: Swiggy's "the offer on your order
     * has been cancelled" or a bank's "accept this offer" must never reach an application at the same company.
     */
    private static final Pattern JOB_CONTEXT = p("\\b(?:candidate|candidates|candidacy|candidature|applicant|position|role|job|"
            + "vacancy|vacancies|interview\\w*|phone screen|screening call|recruit(?:er|ers|ment|ing)|hiring (?:team|manager|process|"
            + "panel)|resume|cv|offer letter|appointment letter|assessment|requisition|employment|designation|ctc|internship|"
            + "intern|sde|swe|fresher|freshers|trainee|(?:talent|recruiting|people) team|talent acquisition|date of joining|"
            + "joining date)\\b");
    /** Sender names and addresses of recruiting teams: "Acme Careers", careers@, talent@, hr@, jobs@. */
    private static final Pattern RECRUITING_SENDER = p("(?:^|[^a-z])(?:careers?|jobs?|recruit\\w*|talent\\w*|hiring|hr|"
            + "human resources|staffing|campus)(?:$|[^a-z])");
    /** The mail is about the reader's own application (overrides the cold-outreach guard). */
    private static final Pattern OWN_APP = p("\\b(?:your (?:job |recent |online )?(?:application|candidacy|candidature)|you (?:have |'ve |"
            + "recently |just )?applied|applied (?:for|to) (?:the|our|a|an)\\b|for applying|(?:interest|applying) (?:in|for|to) "
            + "(?:the|our) [^.\\n]{0,60}\\b(?:position|role|job|opening)|the (?:position|role|job) (?:you|that you) applied|"
            + "your interview|(?:interviewing|interviewed|speaking|meeting) with us|(?:after|following) (?:your|our|the) (?:recent )?"
            + "(?:interviews?|discussions?|conversations?)|application (?:id|number|no|reference)|requisition|req(?:uisition)? ?"
            + "(?:id|#|no)\\b)");
    /**
     * A free-mail sender must name the reader's own application ("your application for the Java role"): "your interview is
     * scheduled at TCS Chennai" from a Gmail address is how interview scams start.
     */
    private static final Pattern OWN_APP_STRICT = p("\\b(?:your (?:job |recent |online )?application (?:for|to|with|at)|you (?:have |'ve )?"
            + "applied (?:for|to)|(?:for|on) applying (?:for|to)|thank(?:s| you) for (?:applying|your (?:job )?application)|"
            + "application (?:id|number|no|reference))\\b");
    /** Recruiter cold outreach for jobs the reader never applied to: a new opportunity, not a status. */
    private static final Pattern COLD_OUTREACH = p("\\b(?:came across your (?:profile|resume|cv)|found your (?:profile|resume|cv)|"
            + "(?:saw|viewed|reviewed|went through) your (?:linkedin |naukri )?profile|your profile (?:matches|is a (?:good |great |"
            + "strong |perfect )?(?:match|fit)|looks|seems|stood out|caught)|are you (?:open|interested|looking|available for a "
            + "change)|open to (?:new |exploring )?(?:opportunities|roles|a (?:new )?(?:role|change|opportunity))|exciting (?:new )?"
            + "(?:job )?(?:opportunity|role|position|opening)|(?:share|send|forward|mail) (?:me |us )?(?:your |an? )?(?:updated |"
            + "latest |current )?(?:resume|cv|profile)|interested candidates|urgent(?:ly)? (?:requirement|opening|hiring|need)|"
            + "immediate joiners?|walk[- ]?in|hiring drive|recruitment drive|mega drive|our client|(?:current|expected) ctc|"
            + "notice period|we are hiring|we're hiring|job opening for|let me know if you(?:'re| are) interested|would you be "
            + "interested|if (?:you are |you're )?interested)\\b");

    // ------------------------------------------------------------------ the statuses

    /** Words right before an offer phrase that turn it into a rejection ("we are unable to offer you the position"). */
    private static final Pattern NEGATED = p("(?:\\bnot|\\bunable to|\\bcan't|\\bcannot|\\bcan not|\\bwon't|\\bwill not|"
            + "\\bnot able to|\\bnot in a position to|\\bno longer|\\bnot be able to)\\s*$");
    /**
     * After "offer you": not an offer when the same sentence offers an interview, a test, a round or a place on a course
     * ("we would like to offer you an interview for the Java role", "a place in the final round of interviews").
     */
    private static final String NOT_A_JOB_OFFER = "(?![^.\\n]{0,60}\\b(?:interview\\w*|apply\\w*|assessments?|tests?|rounds?|"
            + "screening|discussions?|calls?|chats?|webinars?|sessions?|courses?|beta|testers?|ambassadors?|volunteers?|demo|"
            + "discount\\w*|deals?|cashback|coupons?|memberships?|subscriptions?|trials?|upgrades?|loans?|cards?|waitlist|"
            + "waiting list|talent (?:pool|community|network)|chance to)\\b)";
    /** Offer phrases that name the job itself ("pleased to offer you the position", "your offer letter is attached"). */
    private static final Pattern OFFER = p("(?:\\b(?:pleased|happy|delighted|thrilled|excited|glad|privileged|honou?red) to (?:formally )?"
            + "offer you\\b" + NOT_A_JOB_OFFER + "[^.\\n]{0,50}?\\b(?:position|role|job|post|employment|internship)\\b(?!-)"
            + "|\\b(?:pleased|happy|delighted|thrilled|excited|glad|privileged|honou?red) to (?:formally )?extend (?:to you |you )?"
            + "(?:an?|this|the|our) (?:formal |conditional |verbal |written |official |final )?(?:job |employment )?offer"
            + "\\b(?=[^.\\n]{0,60}\\b(?:position|role|job|post|employment|internship)\\b)"
            + "|\\b(?:would|'d|we) like to (?:formally )?(?:offer you\\b" + NOT_A_JOB_OFFER + "[^.\\n]{0,50}?\\b(?:position|role|job|post|"
            + "employment|internship|opportunity to join)\\b(?!-)|extend (?:you )?(?:an?|the|our) (?:formal |job |employment )?offer"
            + "\\b(?=[^.\\n]{0,60}\\b(?:position|role|job|post|employment|internship)\\b))"
            + "|\\boffer you" + NOT_A_JOB_OFFER + " (?:the |a |an )?(?:full[- ]time |part[- ]time |permanent |contract(?:ual)? )?"
            + "(?:position|role|job|post|employment|internship)\\b(?!-)"
            + "|\\b(?:the attached|attached|enclosed|herewith|digital|signed|formal|provisional|final|official|revised|updated) offer "
            + "letter\\b(?!s)"
            + "|\\b(?:your|the) offer letter (?:is |has been |was )?(?:attached|enclosed|released|issued|generated|shared|"
            + "sent|ready)"
            + "|\\b(?:released|issued|shared|sent|attached|enclosed|extended)(?: you| to you)? (?:your |the |an |our )?offer letter\\b(?!s)"
            + "|\\b(?:offer of employment|employment offer|letter of (?:offer|appointment)|appointment letter)\\b(?!s)"
            + "|\\b(?:pleased|happy|delighted|glad|excited) to inform you that you (?:have been|are|were|'ve been) (?:selected|chosen|"
            + "hired) for the (?:position|role|post|job)\\b)");
    /**
     * Offer phrases that marketing uses too ("accept the offer", "congratulations on your offer", "we are excited to share this
     * offer"): they count only in a mail that also names the job, its pay or joining.
     */
    private static final Pattern OFFER_WEAK = p("(?:\\b(?:pleased|happy|delighted|thrilled|excited|glad) to (?:make you an offer|"
            + "share (?:your|the|this) offer)|\\b(?:your|the attached|attached) offer letter\\b(?!s)|\\boffer letter (?:for|from|to) "
            + "(?:the |you)|\\b(?:your|this|the|our) (?:job|formal|written|conditional|verbal|employment|official) offer\\b(?!s)"
            + "|\\b(?:accept|accepting|acceptance of) (?:our|the|this|your) (?:job |employment )?offer\\b(?!s)(?! to\\b)|\\boffer acceptance"
            + "|\\bcongratulations[!,.]*\\s*(?:on|for) (?:your )?(?:job offer|offer\\b|being selected for the (?:position|role|post|"
            + "job)))");
    /** What a real job offer talks about besides the offer itself. */
    private static final Pattern OFFER_CONTEXT = p("\\b(?:position|role|designation|ctc|compensation|salary|remuneration|stipend|"
            + "joining|date of joining|start date|employment|internship|onboarding|candidature|interview\\w*|your application)\\b");
    /** The offer went to someone else or was taken back: a rejection even though "offer" words are present. */
    /** Past or decided only: "this offer is withdrawn if not accepted by 5 Jan" is part of a real offer. */
    private static final Pattern REVISED_OFFER = p("\\b(?:revised|new|updated|fresh|corrected|amended) (?:job |employment )?offer\\b");
    private static final Pattern OFFER_LOST = p("(?:\\boffer\\b" + gap(60) + "\\b(?:has been|had been|was) (?:rescinded|withdrawn|"
            + "revoked|retracted|cancel(?:l)?ed)|\\brescinded (?:the|your|our|this) (?:job )?offer|\\b(?:decided|had|have) to (?:rescind|"
            + "withdraw|revoke) (?:the|your|our|this) (?:job )?offer|"
            + "\\b(?:offered|extended an offer for) the (?:position|role|job) to (?:another|a different|an?(?:other)?)\\b|"
            + "\\bextended (?:an|the|our) offer to (?:another|a different|an?(?:other)?|the other) (?:candidate|applicant|person|"
            + "individual)|\\b(?:another|a different) candidate (?:has )?accepted (?:the|our) offer)");
    /** Up to N characters of one sentence, never across "until", "unless", "if", "once" ... (keeps conditions out of a match). */
    private static String gap(int n) {
        return "(?:(?!\\b(?:until|unless|once|when|if|after|before|will|should)\\b)[^.\\n]){0," + n + "}?";
    }

    private static final Pattern REJECTED = p("(?:\\bnot (?:be )?(?:moving|progressing|proceeding|going|taking (?:it|this|things|your "
            + "application)) (?:any )?(?:forward|ahead|further)\\b"
            + "|\\bwon't be (?:moving|progressing|proceeding|going|taking (?:it|this|your application)) (?:any )?(?:forward|ahead|further)\\b"
            + "|(?:\\bnot|n't|\\bunable to|\\bno longer)(?: be)?(?: able to)? (?:move|moving|proceed|proceeding|progress|progressing|"
            + "continue|continuing|take|taking|go|going|advance|advancing|consider|considering|pursue|pursuing)(?: (?:forward|ahead|"
            + "further))?(?: with)? (?:your|you|the|this) (?:application|candidacy|candidature|profile|cv|resume|recruitment process|"
            + "process)\\b"
            + "|\\bdecided (?:not to|to not|against) (?:move|moving|proceed|proceeding|progress|advance|pursue|continue|take|taking|"
            + "invite|inviting|offer|offering|consider|considering|shortlist|go|going|extend)"
            + "|\\b(?:move|moving|proceed|proceeding|go|going|continue|continuing|progress|progressing) (?:forward |ahead )?with "
            + "(?:other|another|different|more|stronger|alternative|a different|an(?:other)? alternative)\\b[^.\\n]{0,40}?"
            + "\\b(?:candidates?|applicants?|profiles?|individuals?|people|talent)\\b"
            + "|\\b(?:move|moving|proceed|proceeding|go|going) (?:forward|ahead) with (?:candidates|applicants|those|someone|"
            + "a candidate|an applicant|individuals) (?:whose|who|that)\\b"
            + "|\\bpursu(?:e|ing) (?:other|another|different) (?:candidates?|applicants?|profiles?)"
            + "|\\bno longer (?:be )?(?:under consideration|being considered|considering you|in consideration|considered|in the running)"
            + "|\\b(?:position|role|job|vacancy|opening|requisition|post|job posting)\\b" + gap(40) + "\\b(?:has|have|is|was) (?:now |"
            + "already |since )?(?:been )?(?:filled|closed(?! for (?:new |further )?applications)|cancel(?:l)?ed|withdrawn)\\b"
            + "|\\brequisition\\s*-\\s*cancel(?:l)?ed\\b"
            + "|\\b(?:have|has) (?:now |already )?(?:filled|closed) (?:the|this|that) (?:position|role|vacancy|opening|requisition)"
            + "|\\b(?:position|role|job|opening)\\b" + gap(30) + "\\b(?:is|has been) no longer (?:available|open)\\b"
            + "|\\b(?:you|your (?:application|profile|candidacy|candidature|resume|cv))\\b" + gap(30) + "\\b(?:have|has|had|were|was|are|"
            + "is)(?: not|n't)(?: been)? (?:selected|shortlisted|chosen|successful|progressed|moved forward|accepted|approved|"
            + "taken (?:forward|further|ahead))\\b"
            + "|\\b(?:you|your)\\b" + gap(30) + "\\b(?:have|has|had|did)(?: not|n't) (?:clear(?:ed)?|qualif(?:y|ied)|pass(?:ed)?|"
            + "make it (?:to|through))\\b(?=[^.\\n]{0,50}\\b(?:rounds?|interview\\w*|tests?|assessments?|screening|selection|"
            + "cut-?off|stages?|criteria|evaluation|process|bar)\\b)"
            + "|\\bdecided to (?:proceed|continue|go ahead|move ahead) with (?:other |another |different )?(?:candidates?|applicants?|"
            + "individuals|profiles?)\\b"
            + "|\\bnot (?:been )?selected (?:to (?:move|proceed|progress)|for (?:the |this |further |an? )?(?:next|interview|position|role|"
            + "further|stage|round))"
            + "|\\b(?:selected|chosen|hired|identified) (?:another|a different|an alternative|other|a more (?:suitable|qualified|"
            + "experienced)|an internal|an external) (?:candidate|applicant|person|individual)"
            + "|\\b(?:unable|not able|not in a position) to (?:offer you|move (?:you )?forward|(?:proceed|progress)(?! with (?:the |your |this "
            + "|our )?(?:interview|call|meeting|slot|discussion|schedul\\w*|test|assessment|round))|take (?:your application|"
            + "you|this) (?:any )?further|consider your|shortlist you|invite you|extend (?:you )?an offer)"
            + "|\\b(?:won't|will not|cannot|can't|can not|are unable to|aren't able to|are not able to) (?:be )?(?:able to )?(?:offer you|"
            + "invite you|consider (?:you|your)|shortlist you|move you forward|progress you|progress your|proceed with your|"
            + "take your application)"
            + "|\\b(?:did|does|do) not (?:meet|match|fit|align with) (?:the |our |all (?:of )?(?:the |our )?)?(?:minimum |basic |key )?"
            + "(?:qualifications|requirements|criteria)"
            + "|\\b(?:decided to )?go(?:ing)? in a different direction"
            + "|\\b(?:application|candidacy|candidature)\\b" + gap(20) + "\\b(?:was|has been|is|were) unsuccessful|\\bunsuccessful "
            + "(?:on this occasion|this time|at this time)|\\byou (?:were|have been) unsuccessful"
            + "|\\bregret to (?:inform|advise|tell|let) you that\\b(?=[^.\\n]{0,160}\\b(?:application|candidature|candidacy|profile|"
            + "position|role|selection|selected|shortlist\\w*|offer|job|candidates?|opening|vacancy|requisition)\\b)" + gap(100)
            + "\\b(?:not|unable|unsuccessful|other candidates|another candidate|filled|closed)\\b"
            + "|\\byour application (?:was|has been) (?:rejected|declined)\\b|\\bapplication (?:status|update):? ?(?:rejected|declined|"
            + "unsuccessful)\\b)");
    /** Status labels that job portals use (Naukri, Indeed, Wellfound, Instahyre). */
    /** A portal's round-up of several applications: "Application status updates", "Updates on 3 applications". */
    private static final Pattern MULTI_APP_SUBJECT = p("\\b(?:updates|applications|statuses|\\d+ (?:jobs?|applications?|updates?))\\b");
    private static final Pattern STATUS_LABEL = p("\\b(?:not selected|not shortlisted|application (?:viewed|sent|submitted)|"
            + "viewed by|shortlisted|rejected|expired)\\b");
    /** A portal selling its paid services ("your application is not shortlisted ... upgrade to Naukri FastForward"). */
    private static final Pattern BOARD_PROMO = p("\\b(?:upgrade|fast ?forward|premium|paid (?:service|plan)|resume (?:writing|"
            + "services?|display)|boost your (?:profile|application)|priority applicant|featured (?:applicant|profile)|buy now|"
            + "plans? start(?:ing)? (?:at|from)|subscribe)\\b");
    private static final Pattern BOARD_REJECTED = p("(?:\\bnot selected by (?:the )?(?:employer|recruiter|company)|\\b(?:application|"
            + "profile|you)\\b[^.\\n]{0,20}?\\bnot (?:shortlisted|accepted)\\b|\\b(?:application|applications) (?:has |have )?expired\\b)");
    private static final String IV_ADJ = "(?:phone|video|virtual|online|in[- ]person|onsite|on-site|technical|hr|final|first|second|"
            + "third|next|initial|preliminary|panel|face[- ]to[- ]face|f2f|telephonic|zoom|teams|one[- ]way|recorded|live|coding|"
            + "managerial|behaviou?ral)";
    private static final Pattern INTERVIEW = p("(?:\\binterview (?:invitation|invite|confirmation|confirmed|scheduled|rescheduled|"
            + "reminder|availability|request|details|slot|schedule|call letter|link|timing|time slot)\\b"
            + "|\\binvit(?:e|ed|es|ing|ation) (?:you )?(?:to|for) (?:an? |the |your |our )?(?:" + IV_ADJ + "[ -])*(?:interview|"
            + "screening call|phone screen)"
            + "|\\b(?:would|'d) (?:like|love|want) to (?:invite you|schedule|arrange|set up|book|have|line up|organi[sz]e)\\b[^.\\n]{0,40}?"
            + "\\b(?:interview|phone screen|screening call|technical (?:round|discussion)|hr (?:round|discussion))"
            + "|\\byour (?:upcoming |scheduled |next |first |second |final |technical |hr )?interview (?:(?:is|was) (?:now |also )?"
            + "(?:scheduled|confirmed|booked|rescheduled|arranged|set|fixed|on|at|tomorrow|today|in \\d)|has been|with|for|on|at|"
            + "tomorrow|today)\\b"
            + "|\\b(?:the|an|this) interview (?:is|has been) (?:scheduled|confirmed|booked|rescheduled|arranged|set up|fixed|moved)"
            + "|\\byour (?:upcoming )?interview (?:will be|is being) (?:scheduled|arranged|set up|confirmed)"
            + "|(?:schedule|book|pick|choose|select|confirm) (?:a |your |an |the )?(?:time |slot |time slot )?(?:for )?(?:your |the |an? )?"
            + "(?:interview|phone screen)\\b)");
    /**
     * Interview words without an invitation ("technical interview", "phone screen"): they count only in a mail to the reader
     * (applicant system, own application, "you" in the same sentence, or a meeting link), never in news ("in his first video
     * interview since the IPO").
     */
    /** A new interview invitation, which a rejection for another role may carry. */
    private static final Pattern INTERVIEW_INVITE = p("\\b(?:invit(?:e|ing) you (?:to|for) (?:an? |the |another )?(?:\\w+ ){0,3}"
            + "interview|(?:would|'d) (?:like|love) to (?:invite you|schedule|arrange|set up|offer you)\\b[^.\\n]{0,40}?\\binterview|"
            + "offer you (?:an? |the )?(?:opportunity to |chance to )?interview)");
    private static final Pattern INTERVIEW_GENERIC = p("(?:\\b(?:technical|hr|managerial|final|panel|onsite|on-site|f2f|"
            + "face[- ]to[- ]face|telephonic|phone|video|virtual|in[- ]person|first|second|third|1st|2nd|3rd|initial|preliminary|"
            + "behaviou?ral|coding|system design) (?:round of )?interviews?\\b"
            + "|\\b(?:technical|hr|managerial|panel) round\\b|\\bphone screen\\b|\\bscreening call\\b|\\brecruiter (?:call|screen)\\b)");
    private static final Pattern YOU = p("\\b(?:you|your)\\b");
    /** Progress without the word interview: shortlisted, moved to the next round (checked after assessments). */
    private static final Pattern PROGRESS = p("(?:\\b(?:you have been|you've been|you are|you're|your (?:profile|application|resume|cv|"
            + "candidature|candidacy) (?:has been|have been|is|was)) (?:(?:shortlisted|moved forward|progressed|advanced)"
            + "\\b(?! for the (?:position|role|post|job) of)|(?:selected|chosen)\\b(?=[^.\\n]{0,40}\\b(?:next|further|following|"
            + "second|final|technical|hr|interview\\w*|rounds?|stages?|discussions?|assessments?|tests?)\\b))"
            + "|\\b(?:move|moving|progress|progressing|advance|advancing|invite|inviting) you (?:forward )?to the next (?:round|stage|step)"
            + "|\\b(?:moved|progressed|advanced) (?:you )?to the next (?:round|stage|step))");
    private static final Pattern ASSESS_NEXT = p("^[^.\\n]{0,40}?\\b(?:assessment|test|coding challenge|assignment|exercise)\\b");
    /** "Round 2 of CodeVita", but not "round 2 of the interview process". */
    private static final String CONTEST_ROUND = "round \\d+ of(?! (?:the |our |your )?(?:interview|selection|hiring|recruitment|"
            + "assessment|technical|hr|evaluation|screening)\\w*)";
    /** "Selected for Round 2 of CodeVita Season 12", "shortlisted for the Grand Finale": contests and programmes, not hiring. */
    private static final Pattern CONTEST_NEXT = p("^[^.\\n]{0,60}?\\b(?:" + CONTEST_ROUND + "|season|finale|hackathon|contest|competition|"
            + "challenge|quiz|olympiad|scholarship|fellowship|program(?:me)?|course|cohort|batch|award|event|conference|summit|"
            + "workshop|bootcamp|league|championship|giveaway|lucky draw)\\b");
    private static final Pattern CONTEST = p("\\b(?:" + CONTEST_ROUND + "|season \\d+|(?:grand )?finale|leaderboard|track (?:winners?|"
            + "results?)|(?:coding|programming|case study) (?:competition|challenge|contest))\\b");
    /** Where a portal's mail stops talking about your application and starts recommending other jobs. */
    private static final Pattern MORE_JOBS = p("\\b(?:similar jobs|jobs similar to|recommended (?:jobs|for you)|you may also like|"
            + "more jobs for you|people also (?:applied|viewed)|jobs you may be interested in|other jobs)\\b");
    private static final Pattern SCHEDULING = p("(?:\\b(?:share|provide|send|let us know|confirm|indicate|give us) your availability|"
            + "\\byour availability (?:for|to|this|next|over)|\\brequest(?:ing)? (?:your )?availability|\\b(?:select|choose|pick|book) "
            + "(?:a |your |an )?(?:time|slot|time slot)\\b|\\bself[- ]schedul\\w*|\\bavailable (?:time )?slots|\\bcalendar invit\\w*|"
            + "\\bmeeting link|\\bjoin (?:the|this|your) (?:meeting|call|interview)|meet\\.google\\.com/|teams\\.microsoft\\.com/|"
            + "zoom\\.us/j/|join with google meet|microsoft teams meeting)");
    private static final Pattern INTERVIEW_WORD = p("\\b(?:interview\\w*|phone screen|screening (?:call|round)|technical (?:round|"
            + "discussion)|hr (?:round|discussion)|hiring manager)\\b");
    /** "We'd like to schedule a call": an interview only for the reader's own application. */
    private static final Pattern CALL_REQUEST = p("(?:\\b(?:would|'d) (?:like|love|want) to (?:schedule|arrange|set up|have|invite you "
            + "(?:to|for)|book) (?:an? |the )?(?:quick |short |brief |introductory |intro |initial |telephonic |phone |video |virtual )?"
            + "(?:call|chat|conversation|discussion|meeting|connect)\\b|\\b(?:are you|would you be) available for (?:an? |the )?"
            + "(?:quick |short |brief |introductory |initial |telephonic |phone |video )?(?:call|chat|conversation|discussion)\\b)");
    private static final Pattern CANCELLED = p("(?:^(?:canceled|cancelled)(?: event)?\\s*:|\\b(?:interview|meeting|event|call)\\b"
            + "[^.\\n]{0,30}\\b(?:has been |is |was )?cancel(?:l)?ed\\b|\\bcancel(?:l)?ation\\b)");
    private static final Pattern RESCHEDULED = p("\\b(?:reschedul\\w*|new time|moved to|updated invitation)\\b");
    private static final Pattern SALES_MEETING = p("\\b(?:demo|product tour|consultation|coaching|mentor(?:ing|ship)?|webinar|sales|"
            + "pricing|discovery call|strategy session|therapy|counsel(?:l)?ing|tuition|lesson|class)\\b");

    private static final Pattern ASSESS_STRONG = p("(?:\\btake[- ]home (?:assignment|test|challenge|exercise|task|project|assessment)"
            + "|\\b(?:assessment|test|challenge) (?:link|invitation|invite|details|instructions|reminder|confirmation|deadline|window)\\b"
            + "|\\binvite(?:s|d)? you to (?:take|complete|attempt|participate in|appear for|undertake) (?:an? |the |our |this |your )?"
            + "(?:online |coding |technical |short |brief |hiring |skills? |aptitude )?(?:test|assessment|challenge|exercise|evaluation|quiz)"
            + "|\\b(?:complete|take|attempt|finish|appear for) (?:the|your|this|an?|our) (?:online |coding |technical |hackerrank |"
            + "hackerearth |codility |mettl |codesignal |imocha |testgorilla |aptitude |short |brief )?(?:assessment|test|"
            + "coding challenge|technical challenge|coding exercise)\\b"
            + "|\\bthank(?:s| you) for (?:completing|submitting|taking|attempting|scheduling) (?:the|your) (?:online |coding |technical )?"
            + "(?:assessment|test|challenge|assignment)"
            + "|\\bassessment confirmation\\b)");
    private static final Pattern ASSESS_TYPE = p("\\b(?:online|coding|technical|aptitude|programming|skills?|psychometric|cognitive|"
            + "domain|written|hiring|pre-employment|screening) (?:assessment|test|challenge|exercise|evaluation|quiz)\\b");
    private static final Pattern ASSESS_BRAND = p("(?:\\b(?:hackerrank|hackerearth|codility|mettl|codesignal|imocha|testgorilla|hirepro|"
            + "amcat|shl|talview|cocubes|hirevue|xobin|devskiller)\\b[^.\\n]{0,60}?\\b(?:test|assessment|challenge|link|invit\\w*)\\b|"
            + "\\b(?:test|assessment|challenge|link|invit\\w*)\\b[^.\\n]{0,60}?\\b(?:hackerrank|hackerearth|codility|mettl|codesignal|"
            + "imocha|testgorilla|hirepro|amcat|shl|talview|cocubes|hirevue|xobin|devskiller)\\b)");
    /** From a company or a free-mail address, a test only counts as part of a hiring process. */
    private static final Pattern ASSESS_CONTEXT = p("\\b(?:(?:hiring|selection|recruitment|interview|screening) (?:process|stage|step)|"
            + "as (?:a |the )?(?:part|next step) of|next step|shortlisted|your application|you applied|candidate|candidature|position|"
            + "role)\\b");
    private static final Pattern ASSESS_ACTION = p("\\b(?:invit\\w*|link|deadline|due|within \\d+|expire\\w*|complete|attempt|take the|"
            + "start the|before)\\b");
    private static final Pattern TEST_INVITE = p("(?:\\binvited you to (?:take|attempt|complete|participate)|\\binvites? you to (?:take|"
            + "attempt|complete)|\\btest (?:invitation|invite|link)|\\bstart (?:the )?test|\\btake the test|the test is already set up "
            + "for you|click the assessment link|image proctored test|invitation key|check system compatibility|test duration|"
            + "tests\\.mettl\\.com|\\btest (?:window|starts|start time|end time|expires|expiry)|\\b(?:start|end|expiry) (?:date|time)\\b)");
    private static final Pattern TEST_DEADLINE = p("\\b(?:invit\\w*|deadline|expire\\w*|within \\d+ (?:hours?|days?))\\b");
    private static final Pattern TEST_INTERVIEW = p("\\b(?:interview (?:scheduled|invitation|invite|confirmation|reminder|link|details)|"
            + "live (?:coding )?interview|codepair|invited you to (?:an? |the )?interview|join (?:the|your) interview|video interview|"
            + "one[- ]way interview|interview with)\\b");
    private static final Pattern TEST_COMMUNITY_SUBJECT = p("\\b(?:contest|hackathon|hiring challenge|challenge (?:is live|starts|"
            + "results)|leaderboard|practice|certification|certificate|certified|webinar|newsletter|prizes?|badges?|streak|rank|"
            + "ranking|30 days of|mock|sprint|community|meetup|bootcamp|course|learn|tutorial|job (?:alert|recommendations?|openings)|"
            + "jobs for you|new jobs|is hiring|semester|university|college|school|exams?|examination)\\b");
    private static final Pattern TEST_COMMUNITY_BODY = p("\\b(?:contest|hackathon|hiring challenge|leaderboard|prizes?|webinar|"
            + "newsletter|new (?:problems|challenges|questions)|practice (?:problems|questions)|interview prep(?:aration)? kit|"
            + "badges?|certificates?|streak)\\b");

    private static final Pattern APPLIED = p("(?:\\b(?:your |the )?(?:job |online )?application (?:for|to) [^.\\n]{1,100}? (?:has been|"
            + "was|is|have been) (?:successfully )?(?:received|submitted|sent|completed?|recorded|registered)"
            + "|\\b(?:your |the )?(?:job |online )?application (?:has been|was|is|have been) (?:successfully )?(?:received|submitted|"
            + "sent|completed?|recorded|registered)"
            + "|\\bwe(?:'ve| have)? (?:successfully |just )?received your (?:job |online )?(?:application|resume|cv|candidature|profile|"
            + "submission)"
            + "|\\bthank(?:s| you)(?: so much| very much)? for (?:applying|your (?:job |recent |online )?application|submitting "
            + "(?:your|an) application|considering (?:a )?(?:career|role|position|employment) (?:at|with))"
            + "|\\byou(?:'ve| have)? (?:successfully )?applied (?:to|for)(?! \\d+ jobs?\\b)"
            + "|\\b(?:job )?application (?:confirmation|acknowledg(?:e)?ment|received|submitted|successful(?:ly submitted)?)\\b"
            + "|\\bconfirmation of (?:your )?(?:job )?application"
            + "|\\b(?:applied|submitted) successfully|\\bsuccessfully (?:applied|submitted)"
            + "|\\byour application (?:is|has been) (?:now )?(?:under|in) review|\\b(?:are|is) (?:currently )?reviewing your application"
            + "|\\byour application for the .{2,80}? job was submitted)");
    private static final Pattern INTEREST = p("\\bthank(?:s| you)(?: so much| very much)? for (?:your |expressing (?:your |an )?)?"
            + "interest in ([^.\\n]{0,80})");
    private static final Pattern JOB_NOUN = p("\\b(?:position|role|job|opening|careers? (?:at|with)|employment|vacancy|"
            + "opportunit(?:y|ies) (?:at|with)|joining (?:us|our team|the team)|working (?:at|with|for) (?:us|our team))\\b");
    private static final Pattern VIEWED = p("(?:\\byour application (?:was|has been) (?:viewed|opened|seen|downloaded)|\\b(?:viewed|opened|"
            + "downloaded|reviewed) your (?:application|resume|cv)\\b|\\bapplication viewed\\b|\\b(?:resume|cv) (?:was |has been )?"
            + "(?:viewed|downloaded)\\b)");
    private static final Pattern PROFILE_VIEW = p("\\b(?:viewed your profile|profile (?:views?|viewed|was viewed|visitors?)|who viewed|"
            + "search appearances|appeared in \\d+ searches|recruiters? (?:are )?(?:viewing|viewed) your profile|\\d+ times|\\d+ "
            + "(?:recruiters|employers|companies))\\b");

    // job-board templates (status.json)
    private static final Pattern LI_SENT = p("^your application was sent to (?<c>.+?)[!.]?$");
    private static final Pattern LI_SENT_ALT = p("^(?:your application to (?<c>.+?) was sent|(?:ihre|deine) bewerbung wurde an (?<c2>.+?) "
            + "gesendet)[!.]?$");
    private static final Pattern LI_VIEWED = p("^your application was viewed by (?<c>.+?)[!.]?$");
    private static final Pattern LI_UPDATE = p("^your application to (?<t>.+?) at (?<c>.+?)[!.]?$");
    private static final Pattern APPLIED_SENT = p("\\b(?:your application was sent|application (?:submitted|sent))\\b");
    private static final Pattern INDEED_APPLIED = p("^indeed application:\\s*(?<t>.+)$");
    private static final Pattern INDEED_COMPANY = p("the following items were sent to (?<c>[^\\n]+?)\\.(?:\\s|$)");
    private static final Pattern NAUKRI_APPLIED = p("^you applied for \\d+ jobs? on\\b");
    private static final Pattern BOARD_APPLIED_SUBJECT = p("\\b(?:thank(?:s| you) for (?:applying|your application)|you(?:'ve| have)? "
            + "(?:successfully )?applied (?:to|for)(?! \\d+ jobs?\\b)|application (?:sent|submitted|received|successful(?:ly submitted)?)|"
            + "applied successfully|successfully applied)\\b");
    private static final Pattern APP_SUBJECT = p("\\b(?:application|applied|candidacy|candidature|your interest)\\b");
    private static final Pattern OFFER_DOCUMENT = p("\\b(?:offer letter|offer of employment|employment (?:offer|agreement|contract)|"
            + "appointment letter|letter of (?:offer|appointment)|joining (?:letter|kit|formalities))\\b");

    // ------------------------------------------------------------------ conditional wording

    /** Wording before a phrase, in the same sentence, that makes it hypothetical ("if shortlisted, we will invite you ..."). */
    private static final Pattern HYPOTHETICAL_BEFORE = p("(?:\\b(?:if|should (?:we|you|your|the|there|it)|in case|in the event|whether|"
            + "otherwise|failing which|failing that|or else|unless|once (?:we|our|you|your|the)|as soon as|"
            + "when (?:we|our) (?:have|find|decide|receive|review|identify)|"
            + "will (?:reach out|contact you|be in touch|get back|get in touch|let you know|notify you|inform you|be inviting)|"
            + "may (?:contact|reach out|invite|be invited|be contacted)|might|(?:selected|shortlisted|successful|qualified|suitable) "
            + "(?:candidates|applicants|profiles)|(?:candidates|applicants) who)\\b|\\b(?:may|might|could)(?: also)?(?: be)?\\s*$)");
    /** A condition right after the phrase ("we will schedule an interview if your profile matches"). */
    private static final Pattern HYPOTHETICAL_AFTER = p("^[^.\\n]{0,40}?(?:\\bif (?:you are |you're )?(?:shortlisted|selected|suitable|"
            + "successful|qualified|a (?:good )?(?:fit|match))|\\bif (?:your|the) (?:profile|skills|experience|background|application|"
            + "qualifications|candidature)\\b|\\bif (?:we|there) (?:find|is|are|decide)|\\bshould (?:your|you|we)\\b|\\bin case "
            + "(?:you are|your)|\\bonce (?:we|our) (?:review|shortlist|have))");

    private static final Pattern SENTENCE_SPLIT = Pattern.compile("(?<=[.!?])\\s+|\\n");

    /**
     * Where a reply quotes the earlier mail ("On 1 Dec, Acme wrote:", "-----Original Message-----", "&gt; ..."): an old
     * rejection quoted under a new interview invitation is not news. A forward keeps its "From: ... Date:" block, because
     * the forwarded mail is the news.
     */
    private static final Pattern REPLY_QUOTE = p("(?m)^(?:>|-{2,} ?original message ?-{2,}|on\\b[^\\n]{0,200}(?:\\n[^\\n]{0,100})?"
            + "\\bwrote:[ \\t]*$)");
    private static final Pattern REPLY_HEADER = p("(?m)^from: [^\\n]{1,200}\\n(?:sent|date): ");
    private static final Pattern FORWARD = p("^\\s*(?:(?:re|aw)\\s*:\\s*)*(?:fwd?|fw|wg|tr)\\s*:");

    /** The mail above the quoted earlier mail of a reply. */
    public static String withoutQuote(String text, boolean forward) {
        int cut = text.length();
        Matcher q = REPLY_QUOTE.matcher(text);
        if (q.find()) cut = q.start();
        if (!forward) {
            Matcher h = REPLY_HEADER.matcher(text);
            if (h.find() && h.start() < cut) cut = h.start();
        }
        return cut < text.length() ? text.substring(0, cut).trim() : text;
    }

    /** Subject words of an employer's or recruiter's status mail (only these mails' bodies are downloaded). */
    private static final Pattern HEADER_HINT = p("\\b(?:application|applied|applying|candidate|candidacy|candidature|interview\\w*|"
            + "assessment|(?:online|coding|technical|aptitude|written|skills?|hiring) test|test (?:link|invitation|invite)|"
            + "take[- ]home|offer|your interest|position|role|regret|unfortunately|(?:application|candidate|status) update|"
            + "update (?:on|regarding) your|shortlist\\w*|selected|selection|invitation|congratulations|next steps?|recruit\\w*|"
            + "thank you for|thanks for|availability|schedul\\w*|joining|appointment)\\b");

    // ------------------------------------------------------------------ public API

    /** Cheap check on headers only: is this e-mail worth downloading to look for an application status? */
    public static boolean maybeStatus(String senderDomain, String subject) {
        Sender s = senderOf(senderDomain, "");
        if (s == Sender.IGNORED) return false;
        if (s != Sender.COMPANY && s != Sender.FREE_MAIL) return true;
        return HEADER_HINT.matcher(cleanSubject(head(subject, MAX_SUBJECT))).find();
    }

    /** Longer subjects and sender headers are not real status mails; capping them keeps every pattern fast. */
    private static final int MAX_SUBJECT = 300;
    private static final int MAX_FROM = 500;
    /** The raw body is cut before clean-up (whitespace and zero-width padding shrink it); the status is near the top. */
    private static final int MAX_RAW_BODY = 20_000;
    private static final int MAX_BODY = 4000;

    private static String head(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** The end of a long From header: the address is last ("Name &lt;address&gt;"). */
    private static String tail(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(s.length() - max);
    }

    /**
     * @param from    the From header, e.g. "Acme Recruiting &lt;no-reply@greenhouse.io&gt;"
     * @param subject the subject line
     * @param body    plain-text body (may be long)
     * @return the status found, or null when the e-mail is not (clearly) about an application
     */
    public static Result classify(String from, String subject, String body) {
        return classify(from, AlertEmailParser.domainOf(from), subject, body);
    }

    /** @param senderDomain the sender's real e-mail domain (trusted), used to recognise applicant systems */
    public static Result classify(String from, String senderDomain, String subject, String body) {
        from = tail(from, MAX_FROM);
        String subj = cleanSubject(head(subject, MAX_SUBJECT));
        boolean forward = FORWARD.matcher(lower(head(subject, MAX_SUBJECT))).find();
        String text = withoutQuote(normalize(head(body, MAX_RAW_BODY)), forward);   // a reply's quoted old mail is not news
        if (text.length() > MAX_BODY) text = text.substring(0, MAX_BODY);   // the status is always near the top
        String domain = lower(head(senderDomain, MAX_FROM)).trim();
        String local = localPart(from);
        Sender sender = senderOf(domain, local);
        if (sender == Sender.IGNORED) return null;
        Found f = detect(sender, domain, subj, text, recruitingSender(from, local));
        if (f == null) return null;
        String company = companyOf(f, sender, from, domain, local, subj, text);
        String title = titleOf(f, sender, subj, text, company);
        return new Result(f.kind(), company, title, Text.cut(f.evidence().replaceAll("\\s+", " ").trim(), 160), f.templated());
    }

    // ------------------------------------------------------------------ detection

    private static Found detect(Sender sender, String domain, String subj, String text, boolean recruiter) {
        if (sender == Sender.JOB_BOARD) return jobBoard(domain, subj, text);
        if (excludedSubject(subj)) return null;
        String raw = subj + "\n" + text;
        if (WITHDRAWN.matcher(raw).find()) return null;
        if (FEE_AMOUNT.matcher(raw).find()) return null;          // also inside sentences that read like fraud warnings
        String all = prepare(raw);
        if (FEE_REQUEST.matcher(all).find()) return null;
        if (sender != Sender.TEST_PLATFORM && ACCOUNT_BODY.matcher(all).find()) return null;
        if (nonJob(subj, all, sender)) return null;
        if (NOT_MY_INTERVIEW.matcher(all).find()) return null;
        boolean ownApp = OWN_APP.matcher(all).find();
        if (!ownApp && COLD_OUTREACH.matcher(all).find()) return null;
        boolean employer = sender == Sender.COMPANY || sender == Sender.FREE_MAIL;
        if (employer && MARKETING_BODY.matcher(raw).find()) return null;      // before "interview masterclass" is stripped
        return switch (sender) {
            case ESIGN -> esign(all);
            case SCHEDULER -> scheduler(subj, all, ownApp);
            case TEST_PLATFORM -> testPlatform(subj, all);
            // a company or free-mail sender needs job words (or a recruiting team's name): its other mail is consumer mail
            default -> sender == Sender.ATS || recruiter || JOB_CONTEXT.matcher(all).find() ? general(sender, all, ownApp) : null;
        };
    }

    /** "Acme Careers", "Neha HR", careers@, talent@, hr.recruitment@: a recruiting team or a recruiter wrote the mail. */
    private static boolean recruitingSender(String from, String local) {
        return RECRUITING_SENDER.matcher(local).find() || RECRUITING_SENDER.matcher(lower(displayName(from))).find();
    }

    private static boolean excludedSubject(String subj) {
        return ALERT_SUBJECT.matcher(subj).find() || MARKETING_SUBJECT.matcher(subj).find() || ACCOUNT_SUBJECT.matcher(subj).find()
                || DRAFT_SUBJECT.matcher(subj).find() || SURVEY.matcher(subj).find() || RSVP_SUBJECT.matcher(subj).find();
    }

    /** Drops disclaimer sentences and strips interview-prep marketing phrases. */
    private static String prepare(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        for (String s : SENTENCE_SPLIT.split(raw)) {
            if (!DISCLAIMER.matcher(s).find()) out.append(s).append('\n');
        }
        return STRIP_MARKETING.matcher(out).replaceAll(" ");
    }

    /** Cards, loans, admissions, visas: only a job word in the subject (or an ATS sender) keeps the mail. */
    private static boolean nonJob(String subj, String all, Sender sender) {
        if (!NON_JOB.matcher(all).find()) return false;
        if (JOB_STRONG.matcher(subj).find()) return false;
        return sender != Sender.ATS || NON_JOB.matcher(subj).find();
    }

    /** Mails from an employer, an applicant system or a recruiter. */
    private static Found general(Sender sender, String all, boolean ownApp) {
        boolean ats = sender == Sender.ATS;
        // "your interview is scheduled at TCS Chennai" from a Gmail address: free mail must name the reader's own application
        if (sender == Sender.FREE_MAIL && !OWN_APP_STRICT.matcher(all).find()) return null;
        Matcher lost = firstReal(OFFER_LOST, all);
        // "the earlier offer was withdrawn and replaced by the attached revised offer letter" is still an offer
        if (lost != null && !REVISED_OFFER.matcher(all).find()) return new Found(Kind.REJECTED, lost);
        Matcher offer = firstReal(OFFER, all, true);
        if (offer == null) {
            // "accept the offer" counts only next to the job's details ("... by 5 Jan. Your joining date is 10 Jan")
            Matcher w = firstReal(OFFER_WEAK, all, true);
            if (w != null && OFFER_CONTEXT.matcher(all.substring(Math.max(0, w.start() - 150), Math.min(all.length(), w.end() + 150)))
                    .find()) offer = w;
        }
        // fake offers come from free mail: such a mail gives no status at all (not even "interview" from its "selected")
        if (offer != null && sender == Sender.FREE_MAIL) return null;
        Matcher rejected = firstReal(REJECTED, all);
        if (offer != null) return rejected == null ? new Found(Kind.OFFER, offer) : null;   // both: unclear
        if (rejected != null) {
            // "not moving forward for SDE-2; however, we would like to offer you an interview for SDE-1": unclear, no status
            return firstReal(INTERVIEW_INVITE, all, true) == null ? new Found(Kind.REJECTED, rejected) : null;
        }
        boolean cancelled = CANCELLED.matcher(all).find() && !RESCHEDULED.matcher(all).find();
        if (!cancelled) {
            Matcher m = firstReal(INTERVIEW, all);
            if (m == null) {
                Matcher g = firstReal(INTERVIEW_GENERIC, all);
                if (g != null && (ats || ownApp || SCHEDULING.matcher(all).find()
                        || YOU.matcher(all.substring(sentenceStart(all, g.start()), sentenceEnd(all, g.end()))).find())) m = g;
            }
            if (m != null) return new Found(Kind.INTERVIEW, m);
            m = assessment(all, ats || ownApp || ASSESS_CONTEXT.matcher(all).find());
            if (m != null) return new Found(Kind.ASSESSMENT, m);
            m = firstReal(PROGRESS, all);
            if (m != null) {
                // "shortlisted for the online assessment" is a test, not an interview; "selected for Round 2 of CodeVita" is a contest
                String next = all.substring(m.end(), Math.min(all.length(), m.end() + 60));
                if (CONTEST_NEXT.matcher(next).find() || CONTEST.matcher(all).find()) return null;
                return new Found(ASSESS_NEXT.matcher(next).find() ? Kind.ASSESSMENT : Kind.INTERVIEW, m);
            }
            m = firstReal(SCHEDULING, all);
            if (m != null && INTERVIEW_WORD.matcher(all).find()) return new Found(Kind.INTERVIEW, m);
            if (ownApp || ats) {
                m = firstReal(CALL_REQUEST, all);
                if (m != null) return new Found(Kind.INTERVIEW, m);
            }
        }
        Matcher m = firstReal(APPLIED, all);
        if (m == null) {
            Matcher i = INTEREST.matcher(all);
            if (i.find() && (ats || ownApp || JOB_NOUN.matcher(i.group(1)).find())) m = i;
        }
        if (m != null) return SURVEY.matcher(all).find() ? null : new Found(Kind.APPLIED, m);
        m = firstReal(VIEWED, all);
        if (m != null && !PROFILE_VIEW.matcher(all).find()) return new Found(Kind.VIEWED, m);
        return null;
    }

    private static Matcher assessment(String all, boolean hiringContext) {
        if (!hiringContext) return null;
        Matcher m = firstReal(ASSESS_STRONG, all);
        if (m != null) return m;
        m = firstReal(ASSESS_TYPE, all);
        if (m != null && ASSESS_ACTION.matcher(all).find()) return m;
        return firstReal(ASSESS_BRAND, all);
    }

    /** LinkedIn, Naukri, Indeed and other portals: only their own status templates and labels. */
    private static Found jobBoard(String domain, String subj, String text) {
        Matcher m;
        if (inDomains(domain, List.of("linkedin.com"))) {
            if ((m = LI_SENT.matcher(subj)).find()) return new Found(Kind.APPLIED, m.group(), true, m.group("c"), null);
            if ((m = LI_SENT_ALT.matcher(subj)).find()) {
                return new Found(Kind.APPLIED, m.group(), true, m.group("c") != null ? m.group("c") : m.group("c2"), null);
            }
            if ((m = LI_VIEWED.matcher(subj)).find()) return new Found(Kind.VIEWED, m.group(), true, m.group("c"), null);
            if ((m = LI_UPDATE.matcher(subj)).find()) {
                // "Your application to <Title> at <Company>": the same subject carries other updates, so the body decides
                String c = m.group("c"), t = m.group("t");
                String body = prepare(ownPart(text));
                Matcher r = firstReal(REJECTED, body);
                if (r == null) r = firstReal(BOARD_REJECTED, body);
                if (r != null) return new Found(Kind.REJECTED, r.group(), true, c, t);
                if ((r = VIEWED.matcher(body)).find()) return new Found(Kind.VIEWED, r.group(), true, c, t);
                if ((r = APPLIED_SENT.matcher(body)).find()) return new Found(Kind.APPLIED, r.group(), true, c, t);
                return null;
            }
            return null;   // everything else LinkedIn sends is alerts, network news, messages or marketing
        }
        if (inDomains(domain, List.of("indeed.com", "indeedmail.com", "indeedemail.com")) && (m = INDEED_APPLIED.matcher(subj)).find()) {
            Matcher c = INDEED_COMPANY.matcher(text);
            return new Found(Kind.APPLIED, m.group(), true, c.find() ? c.group("c") : null, m.group("t"));
        }
        if (inDomains(domain, List.of("naukri.com", "naukrigulf.com")) && (m = NAUKRI_APPLIED.matcher(subj)).find()) {
            return new Found(Kind.APPLIED, m.group(), true, null, null);   // the applied jobs are the cards in the mail
        }
        if (excludedSubject(subj) || PROFILE_VIEW.matcher(subj).find()) return null;
        // a round-up of several applications ("Application status updates") names no single status
        if (MULTI_APP_SUBJECT.matcher(subj).find() || statusLines(ownPart(text)) > 1) return null;
        String raw = subj + "\n" + ownPart(text);
        if (WITHDRAWN.matcher(raw).find()) return null;
        String all = prepare(raw);
        if (FEE_REQUEST.matcher(all).find() || NON_JOB.matcher(all).find()) return null;
        // a portal advertising its paid services ("not shortlisted? upgrade") is no rejection
        if (APP_SUBJECT.matcher(subj).find() && !BOARD_PROMO.matcher(raw).find() && !MARKETING_BODY.matcher(raw).find()) {
            Matcher r = firstReal(REJECTED, all);
            if (r == null) r = firstReal(BOARD_REJECTED, all);
            if (r != null) return new Found(Kind.REJECTED, r.group(), true, null, null);
        }
        if ((m = VIEWED.matcher(subj)).find()) return new Found(Kind.VIEWED, m.group(), true, null, null);
        if ((m = BOARD_APPLIED_SUBJECT.matcher(subj)).find()) return new Found(Kind.APPLIED, m.group(), true, null, null);
        return null;
    }

    /** How many lines of a portal mail carry a status label (one per application in a round-up). */
    private static int statusLines(String text) {
        int n = 0;
        for (String line : text.split("\n")) if (STATUS_LABEL.matcher(line).find()) n++;
        return n;
    }

    /** A portal mail up to its "Similar jobs" block: the rest is about other jobs ("this job is no longer accepting ..."). */
    private static String ownPart(String text) {
        Matcher m = MORE_JOBS.matcher(text);
        return m.find() ? text.substring(0, m.start()) : text;
    }

    /** Assessment platforms (HackerRank, HackerEarth, Codility, Mettl, CodeSignal, iMocha, ...). */
    private static Found testPlatform(String subj, String all) {
        if (TEST_COMMUNITY_SUBJECT.matcher(subj).find() || TEST_COMMUNITY_BODY.matcher(all).find()) return null;
        if (CANCELLED.matcher(all).find() && !RESCHEDULED.matcher(all).find()) return null;
        Matcher m = firstReal(TEST_INTERVIEW, all);
        if (m != null) return new Found(Kind.INTERVIEW, m);
        m = firstReal(ASSESS_STRONG, all);
        if (m == null) m = firstReal(TEST_INVITE, all);
        if (m == null && TEST_DEADLINE.matcher(all).find()) m = firstReal(ASSESS_TYPE, all);
        return m == null ? null : new Found(Kind.ASSESSMENT, m);
    }

    /** Calendly, GoodTime, calendar invitations: interviews only, never sales demos or personal meetings. */
    private static Found scheduler(String subj, String all, boolean ownApp) {
        if (CANCELLED.matcher(all).find() && !RESCHEDULED.matcher(all).find()) return null;
        if (SALES_MEETING.matcher(all).find()) return null;
        Matcher m = INTERVIEW_WORD.matcher(subj);
        if (m.find()) return new Found(Kind.INTERVIEW, m);
        m = INTERVIEW_WORD.matcher(all);
        return m.find() && ownApp ? new Found(Kind.INTERVIEW, m) : null;
    }

    /** DocuSign and other e-signature mails: an offer only when the document is an offer or employment letter. */
    private static Found esign(String all) {
        Matcher m = OFFER_DOCUMENT.matcher(all);
        return m.find() ? new Found(Kind.OFFER, m) : null;
    }

    /** First match of p that is not hypothetical ("if shortlisted, we will invite you to an interview"). */
    static Matcher firstReal(Pattern p, String text) {
        return firstReal(p, text, false);
    }

    /** @param negatable also skip matches right after "not", "unable to", "cannot" ... (offers) */
    private static Matcher firstReal(Pattern p, String text, boolean negatable) {
        // a question is a teaser, not news ("Got the job offer? Here is how to negotiate"); scheduling questions still count
        boolean statementsOnly = !QUESTIONS_COUNT.contains(p);
        Matcher m = p.matcher(text);
        while (m.find()) {
            String before = text.substring(sentenceStart(text, m.start()), m.start());
            if (negatable && NEGATED.matcher(before.length() > 40 ? before.substring(before.length() - 40) : before).find()) continue;
            if (HYPOTHETICAL_BEFORE.matcher(before).find()) continue;
            if (HYPOTHETICAL_AFTER.matcher(text.substring(m.end(), Math.min(text.length(), m.end() + 120))).find()) continue;
            if (statementsOnly && isQuestion(text, m.end())) continue;
            return m;
        }
        return null;
    }

    private static final Set<Pattern> QUESTIONS_COUNT = Set.of(SCHEDULING, CALL_REQUEST, ASSESS_STRONG, ASSESS_TYPE, ASSESS_BRAND,
            TEST_INVITE);

    private static int sentenceStart(String text, int pos) {
        for (int i = pos - 1; i >= 0; i--) {
            char c = text.charAt(i);
            if (c == '\n') return i + 1;
            if ((c == '.' || c == '!' || c == '?') && i + 1 < pos && Character.isWhitespace(text.charAt(i + 1))) return i + 1;
        }
        return 0;
    }

    /** Index just after the sentence that contains pos (its closing mark included). */
    private static int sentenceEnd(String text, int pos) {
        for (int i = Math.max(0, pos); i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') return i;
            if ((c == '.' || c == '!' || c == '?') && (i + 1 == text.length() || Character.isWhitespace(text.charAt(i + 1)))) return i + 1;
        }
        return text.length();
    }

    private static boolean isQuestion(String text, int pos) {
        int end = sentenceEnd(text, pos);
        return end > 0 && end <= text.length() && text.charAt(end - 1) == '?';
    }

    // ------------------------------------------------------------------ company and title

    /** A capitalised name of up to six words, small joining words allowed ("University of Wisconsin-Madison"). */
    private static final String NAME_WORD = "(?-i:[A-Z0-9][\\w&'-]*(?:\\.(?=\\w)[\\w&'-]*)*)";   // a dot only inside ("Node.js")
    private static final String NAME = "(?<c>" + NAME_WORD + "(?:\\s+(?:(?:of|and|de|du|la|for|&)\\s+)?" + NAME_WORD + "){0,5})";
    private static final List<Pattern> SUBJECT_COMPANY = List.of(
            p("(?:thank(?:s| you) for (?:applying|your application|your interest|considering)|application|applying|applied|"
                    + "candidacy|interest)\\s+(?:to|with|at|in)\\s+(?:(?:the )?(?<t>[^|]+?) (?:position|role|job|opening) (?:at|with) )?"
                    + "(?<c>[^|!.,:;()]+?)\\s*(?:[!.|,:;(]|$| - | for )"),
            // " at " only: calendar subjects put the date after "@" ("Invitation: Interview @ Tue Dec 30, 2026")
            p("(?:application|applying|interview|assessment|offer|candidacy|update|invitation|role|position)\\b[^|@]*?\\sat\\s+"
                    + "(?<c>[^|!.,:;()@]+?)\\s*(?:[!.|,:;(@]|$| - )"),
            p("^[^|]*\\b(?:application|interview|assessment|offer|candidacy|update|invitation|regarding)\\b[^|]*\\|\\s*(?<c>[^|]{2,60}?)"
                    + "\\s*$"));
    /** iMocha-style "Acme | Java Test" (company first) or "Online Assessment - Acme" (company last). */
    private static final List<Pattern> TEST_SUBJECT_COMPANY = List.of(p("^(?:welcome to\\s+)?(?<c>[^|]{2,60}?)\\s*\\|"),
            p("\\s-\\s(?<c>[^-|]{2,60})$"));
    private static final List<Pattern> BODY_COMPANY = List.of(
            p("\\b(?:applying|application|applied|interest)\\s+(?:to|at|with|in)\\s+(?:joining\\s+|working (?:at|with|for)\\s+)?"
                    + "(?:(?:the|our)\\s+)?(?:[^.\\n]{2,80}?\\s+(?:position|role|job|opening)\\s+(?:at|with)\\s+)?" + NAME),
            p("\\bposition of [^.\\n]{2,80}? at " + NAME),
            p("\\bon behalf of " + NAME),
            p(NAME + " (?:has invited you|invited you|invites you|would like to invite you|is inviting you)"),
            p("\\binvited (?:you )?by " + NAME),
            p("\\b(?:join|joining|welcome to) " + NAME),
            p("\\b(?:the|your) " + NAME + " (?:recruiting|recruitment|talent acquisition|talent|hiring|people|hr|careers) team"));
    private static final List<Pattern> LINK_SLUGS = List.of(
            p("(?:job-boards|boards)\\.greenhouse\\.io/(?:embed/job_app\\?for=)?([a-z0-9_-]+)"),
            p("jobs\\.lever\\.co/([a-z0-9._-]+)/"),
            p("jobs\\.ashbyhq\\.com/([^/?#\\s]+)/"),
            p("apply\\.workable\\.com/([a-z0-9-]+)/j/"),
            p("jobs\\.smartrecruiters\\.com/([a-z0-9]+)/"),
            p("([a-z0-9-]+)\\.wd\\d+\\.myworkdayjobs\\.com"),
            p("([a-z0-9-]+)\\.taleo\\.net"),
            p("([a-z0-9-]+)\\.keka\\.com/careers"),
            p("careers-([a-z0-9-]+)\\.icims\\.com"),
            p("([a-z0-9-]+)\\.(?:zohorecruit\\.(?:com|in)|darwinbox\\.(?:in|com)|freshteam\\.com|recruitee\\.com|breezy\\.hr|bamboohr\\.com|"
                    + "teamtailor\\.com)"));
    private static final Set<String> BAD_SLUGS = Set.of("www", "careers", "career", "jobs", "job", "apply", "embed", "j", "app", "api",
            "boards", "job-boards", "hire", "mail", "email", "talent", "recruiting");
    private static final Pattern ICIMS_LOCAL = Pattern.compile("^([a-z0-9-]+)\\+email\\+");
    private static final Pattern NOT_A_COMPANY = p("^(?:the |our |your |this |a |an )?(?:employer|company|team|role|position|job|opening|"
            + "application|us|you|we|it|them|hiring team|recruiting team|talent team|recruitment team|organi[sz]ation|business|firm|"
            + "client|candidate|interview|update|status|next steps?|our team|careers?|jobs?|hr|recruit\\w*|talent acquisition|"
            + "no[- ]?reply|do[- ]?not[- ]?reply|notifications?|system|system system|admin|support|info|linkedin|indeed|naukri|"
            + "glassdoor|instahyre|wellfound|cutshort|foundit|monster|greenhouse|lever|workday|myworkday|workable|ashby|"
            + "smartrecruiters|icims|taleo|successfactors|oracle recruiting|keka|zoho recruit|darwinbox|eightfold|hackerrank|"
            + "hackerearth|codility|mettl|mercer mettl|codesignal|imocha|testgorilla|calendly|goodtime|docusign|google calendar|"
            + "gmail|outlook|zoom|microsoft teams)$");
    private static final Pattern BAD_COMPANY_WORDS = p("(?:\\b(?:application|applied|applying|interview|assessment|position|role|"
            + "update|status|your|you|we|our|thank|thanks|regarding|unfortunately|congratulations|dear|hi|hello|please|this|that)\\b|"
            + "@|https?:|www\\.|^(?:mon|tues?|wed|thu|thurs?|fri|sat|sun)(?:day|nesday|rsday|urday)?\\b|"
            + "\\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.? "
            + "\\d{1,2}\\b|\\b\\d{1,2}(?::\\d\\d)? ?(?:am|pm)\\b)");
    private static final Pattern SENDER_WORDS = p("\\b(?:recruiting|recruitment|talent acquisition|talent|careers?|hiring team|hiring|"
            + "jobs?|hr|human resources|team|no[- ]?reply|do[- ]?not[- ]?reply|notifications?|people|recruiters?|staffing|campus|"
            + "university relations)\\b");
    private static final Pattern VIA = p("\\s*\\(?\\bvia\\b.*$");
    private static final Pattern FROM_AT = p("^.+?\\s+(?:from|at|@)\\s+(.+)$");

    private static final List<Pattern> SUBJECT_TITLE = List.of(
            p("^(?:invitation to interview|interview (?:confirmation|reminder|invitation|invite|schedule|scheduled|request|"
                    + "availability|details|slot)|"
                    + "assessment (?:confirmation|invitation|reminder)|(?:job )?application (?:update|received|submitted|sent|"
                    + "confirmation|acknowledg(?:e)?ment|status)|offer letter|update on your application)\\s*[-:|]\\s*(?<t>[^|]+?)"
                    + "(?:\\s+(?:at|@|with)\\s+[^|]+)?(?:\\s*\\|.*)?$"),
            p("^regarding your (?:job )?application\\s*-\\s*(?<t>[^|]+?)\\s*(?:\\|.*)?$"),
            p("\\b(?:application|applying|candidacy|interest|interview|assessment|offer)\\s+(?:for|to|in)\\s+(?:the\\s+)?"
                    + "(?:position of |role of |post of )?(?<t>[^|]+?)\\s+(?:position\\s+|role\\s+|job\\s+|opening\\s+)?(?:at|with|@)\\s+"),
            p("\\b(?:position|role|post) of (?<t>[^|@]+?)(?:\\s+(?:at|with)\\s+.*)?$"),
            p("\\b(?:for|to) (?:the )?(?<t>[^|]+?) (?:position|role|opening)\\b"));
    private static final List<Pattern> BODY_TITLE = List.of(
            p("\\byour application for the (?<t>[^\\n]{2,80}?) job was submitted"),
            p("\\b(?:for|to) the (?:position|role|post) of (?<t>[^.\\n,]{2,80}?)(?:\\s+(?:at|with)\\s|[.,\\n(]|$)"),
            p("\\bposition of (?<t>[^.\\n]{2,80}?) at "),
            p("\\b(?:for|to|in) the (?<t>[^.\\n,]{2,80}?) (?:role|position|opening|job)\\b"),
            p("\\bapplication for (?:the )?(?:position of )?(?<t>[^.\\n,]{2,80}?)(?: position| role)?(?: at | with |[.,\\n]|$)"),
            p("(?:^|\\n)\\s*(?:role|position|job title|designation)\\s*:\\s*(?<t>[^\\n|]{2,80})"));
    private static final Pattern BAD_TITLE = p("(?:\\b(?:application|applying|applied|interview|assessment|process|next|step|stage|"
            + "round|our|your|you|we|this|that|which|thank|thanks|update|status|regarding|position|role|opportunit\\w*|jobs?|"
            + "careers?|team|company|employment|candidates?|future|other|any|all)\\b|@|https?:)");

    private static String companyOf(Found f, Sender sender, String from, String domain, String local, String subj, String text) {
        String c = validCompany(f.company());
        if (!c.isEmpty()) return c;
        if (sender == Sender.JOB_BOARD) {
            // Never from the body (LinkedIn lists other employers there) or the sender (that is the portal)
            return firstCompany(SUBJECT_COMPANY, subj);
        }
        if (sender == Sender.ESIGN) return "";        // the document's sender is usually a person; matched later by tracked company
        c = firstCompany(sender == Sender.TEST_PLATFORM ? TEST_SUBJECT_COMPANY : SUBJECT_COMPANY, subj);
        if (!c.isEmpty()) return c;
        if (sender != Sender.SCHEDULER) {
            c = firstCompany(BODY_COMPANY, text);
            if (!c.isEmpty()) return c;
        }
        if (sender == Sender.FREE_MAIL) return "";
        String display = displayName(from);
        String strippedRaw = stripSenderWords(display);
        String stripped = validCompany(strippedRaw);
        if (sender == Sender.COMPANY) {
            // "Initech HR" or "Acme" (the domain's own name) name the employer; "Priya Sharma" is a person, so use the domain
            String base = registrableLabel(domain);
            boolean named = !stripped.isEmpty() && (!strippedRaw.equalsIgnoreCase(display.replaceAll("\\s*\\(?\\bvia\\b.*$", "").trim())
                    || Text.norm(display).replace(" ", "").contains(base));
            // "Neha HR <neha.sharma@acme.com>", "Priya (Recruiting) <priya@acme.com>": the name is the recruiter's, not the company's
            String first = Text.norm(stripped).split(" ")[0];
            boolean person = first.length() >= 3 && !base.contains(first) && local.startsWith(first);
            return named && !person ? stripped : validCompany(prettyName(base));
        }
        if (!stripped.isEmpty()) return stripped;
        if (sender == Sender.ATS) {
            if (domain.endsWith("myworkday.com") && !local.matches("(?:no-?reply|donotreply|do-not-reply|notifications?|workday)")) {
                c = validCompany(prettyName(local));                 // acme@myworkday.com, bluebird_analytics@myworkday.com
                if (!c.isEmpty()) return c;
            }
            Matcher icims = ICIMS_LOCAL.matcher(local);              // microsoft+email+...@talent.icims.com
            if (icims.find()) {
                c = validCompany(prettyName(icims.group(1)));
                if (!c.isEmpty()) return c;
            }
        }
        for (Pattern lp : LINK_SLUGS) {
            Matcher m = lp.matcher(text);
            while (m.find()) {
                String slug = m.group(1).toLowerCase(Locale.ROOT);
                if (BAD_SLUGS.contains(slug)) continue;
                c = validCompany(prettyName(slug));
                if (!c.isEmpty()) return c;
            }
        }
        return "";
    }

    private static String titleOf(Found f, Sender sender, String subj, String text, String company) {
        String t = validTitle(f.title(), company);
        if (!t.isEmpty()) return t;
        for (Pattern sp : SUBJECT_TITLE) {
            t = validTitle(groupOf(sp, subj), company);
            if (!t.isEmpty()) return t;
        }
        if (sender == Sender.JOB_BOARD) return "";   // a portal's body lists other jobs too
        for (Pattern bp : BODY_TITLE) {
            t = validTitle(groupOf(bp, text), company);
            if (!t.isEmpty()) return t;
        }
        return "";
    }

    private static String firstCompany(List<Pattern> patterns, String s) {
        for (Pattern p : patterns) {
            String c = firstGroup(p, s);
            if (!c.isEmpty()) return c;
        }
        return "";
    }

    private static String firstGroup(Pattern p, String s) {
        Matcher m = p.matcher(s);
        while (m.find()) {
            String c = validCompany(m.group("c"));
            if (!c.isEmpty()) return c;
        }
        return "";
    }

    private static String groupOf(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() && m.group("t") != null ? m.group("t") : "";
    }

    /** A cleaned company name, or "" when the text is not a usable company name. */
    static String validCompany(String raw) {
        if (raw == null) return "";
        String c = raw.replace("\"", "").replaceAll("\\s+", " ").trim()
                .replaceAll("(?i)\\s+(?:was|has been|is)(?: successfully)? (?:sent|submitted|received)$", "")
                .replaceAll("(?i)\\s+(?:recruiting|recruitment|careers|hiring team|talent acquisition|team|hr)$", "")
                .replaceAll("^[\\s\\-|:]+|[\\s!.,;:|\\-]+$", "")
                .replaceAll("(?i)^the\\s+", "").trim();
        if (c.length() < 2 || c.length() > 80 || c.split(" ").length > 7 || !c.matches("(?s).*\\p{L}.*")) return "";
        if (NOT_A_COMPANY.matcher(c).matches() || BAD_COMPANY_WORDS.matcher(c).find()) return "";
        return Text.cut(c, 120);
    }

    private static String validTitle(String raw, String company) {
        if (raw == null) return "";
        String t = raw.replace("\"", "").replaceAll("\\s+", " ").trim()
                .replaceAll("^[\\s\\-|:]+|[\\s!.,;:|\\-]+$", "")
                .replaceAll("(?i)^(?:the|a|an)\\s+", "")
                .replaceAll("(?i)\\s+(?:position|role|job|opening)$", "").trim();
        if (t.length() < 2 || t.length() > 100 || t.split(" ").length > 12 || !t.matches("(?s).*\\p{L}.*")) return "";
        if (BAD_TITLE.matcher(t).find() || t.equalsIgnoreCase(company) || t.matches("(?i)the|a|an|of|for|to|in")) return "";
        return Text.cut(t, 300);
    }

    /** "Acme Recruiting &lt;no-reply@greenhouse.io&gt;" -> "Acme Recruiting"; "careers@acme.com" -> "". */
    static String displayName(String from) {
        if (from == null) return "";
        int lt = from.lastIndexOf('<');
        if (lt <= 0) return "";
        return from.substring(0, lt).replace("\"", "").replaceAll("\\s+", " ").trim();
    }

    /** "Acme Recruiting" -> "Acme"; "Jane from Acme" -> "Acme"; "Acme via Greenhouse" -> "Acme". */
    private static String stripSenderWords(String display) {
        String d = VIA.matcher(display).replaceAll("").trim();
        Matcher at = FROM_AT.matcher(d);
        if (at.find()) d = at.group(1);
        return SENDER_WORDS.matcher(d).replaceAll(" ").replaceAll("[|()\\[\\]]|\\s-\\s", " ").replaceAll("\\s+", " ").trim();
    }

    /** "bluebird_analytics" -> "Bluebird Analytics"; "ibm" -> "IBM"; "acme" -> "Acme". */
    private static String prettyName(String token) {
        if (token == null || token.isBlank()) return "";
        String t = token.replaceAll("[_.+-]+", " ").trim();
        if (!t.contains(" ") && t.length() <= 3) return t.toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (String w : t.split(" ")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    /** The label before the public suffix: "careers.acme.co.in" -> "acme". */
    public static String registrableLabel(String domain) {
        String[] parts = lower(domain).split("\\.");
        int n = parts.length;
        if (n == 1) return parts[0];
        boolean twoPart = n >= 3 && parts[n - 1].length() == 2 && SECOND_LEVEL.contains(parts[n - 2]);
        return twoPart ? parts[n - 3] : parts[n - 2];
    }

    // ------------------------------------------------------------------ text helpers

    static String cleanSubject(String s) {
        return normalize(s).replace('\n', ' ').replaceAll("(?i)^(?:\\s*(?:re|fwd?|aw|wg|tr)\\s*(?:\\[\\d+\\])?\\s*:\\s*)+", "").trim();
    }

    /** Straight quotes and dashes, no zero-width padding (Indeed preview lines), one space, line breaks kept. */
    static String normalize(String s) {
        if (s == null) return "";
        String t = s.replace('\u2019', '\'').replace('\u2018', '\'').replace('\u201C', '"').replace('\u201D', '"')
                .replace('\u2013', '-').replace('\u2014', '-').replace('\u00A0', ' ')
                .replaceAll("[\\u200B-\\u200F\\u2060\\uFEFF\\u034F\\u00AD]", "");
        return t.replaceAll("[\\t\\x0B\\f\\r ]+", " ").replaceAll(" *\\n[\\n ]*", "\n").trim();
    }

    private static String localPart(String from) {
        if (from == null) return "";
        String a = from.contains("<") ? from.substring(from.lastIndexOf('<') + 1).replace(">", "") : from;
        int at = a.lastIndexOf('@');
        return at < 0 ? "" : a.substring(0, at).trim().toLowerCase(Locale.ROOT);
    }

    private static boolean inDomains(String d, List<String> list) {
        for (String k : list) if (d.equals(k) || d.endsWith("." + k)) return true;
        return false;
    }

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
