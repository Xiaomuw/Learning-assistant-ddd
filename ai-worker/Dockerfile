FROM python:3.13-slim
WORKDIR /app
ENV PYTHONUNBUFFERED=1
COPY ai-worker/requirements.txt ./requirements.txt
COPY backend/requirements.txt ./backend-requirements.txt
RUN pip install --no-cache-dir -r backend-requirements.txt -r requirements.txt
COPY ai-worker/app ./app
COPY contracts ./contracts
COPY backend ./backend
CMD ["python", "-m", "app.worker"]
