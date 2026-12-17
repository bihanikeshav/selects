package app.selects.mobile.ml

/** One zero-shot tag: several phrasings, the best-matching one counts. */
data class TagSpec(
    val key: String,
    val prompts: List<String>,
    /** Added to the logit, so [threshold] sits where this tag's photos separate from the rest. */
    val shift: Float,
    /** Probability at or above which the tag is "on". */
    val threshold: Float = 0.5f,
    /**
     * Member of the contrastive group ([SmartTags.tags]): of all exclusive tags only the one with
     * the highest calibrated logit stays on, so a receipt is not also a payment screenshot.
     */
    val exclusive: Boolean = false,
)

/**
 * Shifts put each tag's boundary (p = 0.5) where hand-labelled photos separate: 148 trip photos
 * (Ladakh, Egypt, Jordan, Thailand, Kazakhstan), 30 photographed documents, 32 screens and
 * screenshots. Raw SigLIP probabilities are tiny (logits of -16 to 0), hence shifts of +3.5..6.
 * Calibration scripts: scratchpad smarts/scripts (evaluate.py, confusion.py).
 *
 * The tags from "receipt" on (utility, junk, artistic, kinds) were calibrated in October 2026 on
 * openly licensed Wikimedia Commons photos plus synthetic renders (photographed paper, phone
 * screenshots, greetings, memes, flyers, accidental shots) against the 1,065 Ladakh trip photos
 * and 93 other trip photos: prompts chosen greedily for recall, shifts put the boundary at least
 * 0.8 logits above every trip photo that is not the tag (0.3 for artistic tags and kinds, after
 * hand-labelling the trip's real dogs as pets). Utility and junk tags are [TagSpec.exclusive].
 * Scripts: scratchpad tags/scripts (select_prompts.py, exclusive.py, final_eval.py).
 */
internal val TAG_SPECS: List<TagSpec> =
    listOf(
    TagSpec(
        "people",
        listOf(
            "a photo of a person",
            "a portrait of a person",
            "a photo of a man posing",
            "a photo of a woman posing",
            "a traveller posing for a photo",
            "a selfie",
            "a group photo of friends",
            "a photo of people",
        ),
        shift = 5.8f,
    ),
    TagSpec(
        "selfie",
        listOf(
            "a selfie",
            "a selfie taken at arm's length",
            "a mirror selfie",
            "a close-up selfie of a face",
        ),
        shift = 4.0f,
    ),
    TagSpec(
        "group",
        listOf(
            "a group photo of friends",
            "a group of people posing together",
            "a photo of a family",
            "two people posing together",
            "a couple posing for a photo",
            "friends sitting together",
        ),
        shift = 5.5f,
    ),
    TagSpec(
        "landscape",
        listOf(
            "a landscape photo",
            "a photo of mountains",
            "a photo of the sea",
            "a photo of a desert",
            "a photo of nature",
            "a scenic view of a valley",
            "a photo of a lake",
            "a photo of snowy mountains",
            "a photo of a beach",
            "a road through the mountains",
            "a mountain valley",
            "a river in a valley",
        ),
        shift = 5.5f,
    ),
    TagSpec(
        "city",
        listOf(
            "a photo of a city street",
            "a photo of buildings",
            "a city skyline",
            "a photo of a town",
            "a busy market street",
            "a photo of historic architecture",
            "a busy street at night",
            "a street with shops",
        ),
        shift = 5.5f,
    ),
    TagSpec(
        "food",
        listOf(
            "a photo of food",
            "a plate of food",
            "a meal at a restaurant",
            "a photo of a drink",
            "street food",
        ),
        shift = 5.0f,
    ),
    TagSpec(
        "document",
        listOf(
            "a photo of a document",
            "a photo of a paper form",
            "a filled-in form",
            "a receipt",
            "a ticket",
            "a boarding pass",
            "an identity card",
            "a page of printed text",
            "a whiteboard with writing",
            "handwritten notes on paper",
        ),
        shift = 4.0f,
    ),
    TagSpec(
        "screen",
        listOf(
            "a screenshot",
            "a screenshot of a phone screen",
            "a screenshot of an app",
            "a photo of a computer screen",
            "a photo of a monitor",
            "a photo of a TV screen",
            "a screenshot of a website",
            "a screenshot of a chat",
            "a screenshot of a map",
            "a photo of a laptop screen",
        ),
        shift = 4.0f,
    ),
    TagSpec(
        "animal",
        listOf(
            "a photo of an animal",
            "a photo of a dog",
            "a photo of a cat",
            "a photo of a bird",
            "a photo of a horse",
            "a photo of a yak",
            "a photo of a camel",
            "a photo of a goat",
            "a photo of fish",
        ),
        shift = 5.5f,
    ),
    TagSpec(
        "night",
        listOf(
            "a photo taken at night",
            "a night sky",
            "a city at night",
            "a dark photo at night",
            "lights at night",
        ),
        shift = 5.0f,
    ),
    TagSpec(
        "detail",
        listOf(
            "a close-up photo of an object",
            "a close-up of a texture",
            "a macro photo",
            "a detail shot",
            "a close-up of carvings",
            "a close-up of a flower",
        ),
        shift = 3.5f,
    ),
    TagSpec(
        "receipt",
        listOf(
            "a printed shop receipt",
            "an invoice",
            "a restaurant bill",
        ),
        shift = 5.42f,
        exclusive = true,
    ),
    TagSpec(
        "ticket",
        listOf(
            "a photo of a ticket",
            "a train ticket",
            "an airline ticket",
        ),
        shift = 3.53f,
        exclusive = true,
    ),
    TagSpec(
        "menu",
        listOf(
            "a restaurant menu",
            "a menu with dishes and prices",
            "a page of a menu",
        ),
        shift = 4.16f,
        exclusive = true,
    ),
    TagSpec(
        "sign",
        listOf(
            "an information panel with paragraphs of text",
            "a price tag",
            "a printed notice",
        ),
        shift = 3.51f,
        exclusive = true,
    ),
    TagSpec(
        "qr",
        listOf(
            "a printed QR code on paper",
            "a scan to pay QR code sticker",
            "a photo of a QR code",
        ),
        shift = 6.28f,
        exclusive = true,
    ),
    TagSpec(
        "map",
        listOf(
            "a map",
            "a tourist map on a board",
            "a street map",
        ),
        shift = 6.25f,
        exclusive = true,
    ),
    TagSpec(
        "idcard",
        listOf(
            "a passport with a visa stamp",
            "an identity card",
            "an identity document with a photo",
        ),
        shift = 5.34f,
        exclusive = true,
    ),
    TagSpec(
        "whiteboard",
        listOf(
            "notes written on a whiteboard",
            "a whiteboard in a meeting room",
            "a whiteboard",
        ),
        shift = 7.40f,
        exclusive = true,
    ),
    TagSpec(
        "greeting",
        listOf(
            "a whatsapp greeting image",
            "a quote by a famous person",
            "सुप्रभात",
            "a festival wishes image",
            "decorative text over a photo of flowers",
            "a good morning image with a cup of tea",
        ),
        shift = 4.55f,
        exclusive = true,
    ),
    TagSpec(
        "meme",
        listOf(
            "a funny meme with a caption",
            "a cartoon meme",
            "a meme from a movie scene with a caption",
            "an anime meme",
            "a funny picture of an animal with a caption",
            "a comic strip",
        ),
        shift = 5.35f,
        exclusive = true,
    ),
    TagSpec(
        "poster",
        listOf(
            "an event poster",
            "a banner for a sale with percent off",
            "a discount offer banner",
            "a restaurant offer poster",
            "a flyer",
            "a promotional graphic with text",
        ),
        shift = 5.10f,
        exclusive = true,
    ),
    TagSpec(
        "chatshot",
        listOf(
            "a whatsapp chat screenshot",
            "a screenshot of whatsapp messages",
            "a phone screenshot of chat bubbles",
        ),
        shift = 4.41f,
        exclusive = true,
    ),
    TagSpec(
        "payment",
        listOf(
            "a screenshot of a successful money transfer",
            "a google pay screenshot",
            "a screenshot of a bank transaction",
        ),
        shift = 3.96f,
        exclusive = true,
    ),
    TagSpec(
        "accidental",
        listOf(
            "an accidental photo of the floor",
            "a very dark blank photo",
            "an accidental photo of feet",
        ),
        shift = 2.10f,
        exclusive = true,
    ),
    TagSpec(
        "longexposure",
        listOf(
            "a long exposure photo",
            "star trails",
            "a long exposure photo of a waterfall",
        ),
        shift = 3.65f,
    ),
    TagSpec(
        "panning",
        listOf(
            "motion blur panning photography",
            "a racing car with motion blur",
            "a panning shot of a skater",
        ),
        shift = 4.94f,
    ),
    TagSpec(
        "silhouette",
        listOf(
            "a backlit silhouette",
            "a dark silhouette of trees at sunset",
            "silhouettes against a bright sky",
        ),
        shift = 4.42f,
    ),
    TagSpec(
        "bokeh",
        listOf(
            "a photo with bokeh",
            "shallow depth of field",
            "shallow depth of field portrait",
        ),
        shift = 3.69f,
    ),
    TagSpec(
        "macro",
        listOf(
            "a macro photo of an insect",
            "a macro photo of a flower",
            "a close-up of a bee on a flower",
        ),
        shift = 5.87f,
    ),
    TagSpec(
        "product",
        listOf(
            "an e-commerce product photo",
            "an object on a plain background",
            "a product photo",
        ),
        shift = 7.35f,
    ),
    TagSpec(
        "pet",
        listOf(
            "a puppy",
            "a cat at home",
            "a photo of a pet dog",
            "a dog at home",
            "a cat sleeping on a bed",
        ),
        shift = 5.27f,
    ),
    // Faces that are not living people: statues, idols, paintings, posters, printed photos,
    // mannequins. Feeds faces/ArtPeople. Calibrated October 2026 on 279 Commons images of art
    // (statues, busts, Egyptian statues and reliefs, temple idols, paintings, murals, posters,
    // printed photos, mannequins, wax figures) against the owner's phone library: the boundary
    // sits 0.3 logits above the 99.8th percentile of the 6,003 photos of the 22 largest real
    // people (10 of them fire). Prompts chosen greedily for macro recall across art kinds.
    // Commons recall 0.80; 228 hand-checked phone photos: 9 on, 8 of them statues or idols.
    // Not exclusive: a statue on a ticket or a poster in a meme keeps its other tag.
    TagSpec(
        "art",
        listOf(
            "a photo of a statue",
            "a painting",
            "a poster with a face",
            "mannequins in a shop window",
            "a hindu deity idol",
            "a buddha statue",
        ),
        shift = 6.32f,
    ),
    )
