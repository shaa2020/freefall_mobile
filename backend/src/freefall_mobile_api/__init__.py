"""Freefall Mobile API: the backend the Android and iOS clients talk to.

It reuses the Freefall brain's provider layer (`freefall.providers`) for every
model call, so Claude, OpenAI, Gemini, OpenRouter, Ollama and LM Studio all go
through the same thin, key-redacting HTTP adapters as the desktop agent.
"""

__version__ = "0.2.0"
