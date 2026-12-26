FROM python:3.11.14-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements-runtime-lock.txt .
RUN pip install --no-cache-dir -r requirements-runtime-lock.txt
COPY app/ app/
USER 10001:10001
CMD ["python", "-m", "app.hosted"]
